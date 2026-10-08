// Experimental on-device OpenMVS adapter. Existing capture models are never replaced.
#include <MVS/Common.h>
#include <MVS/Scene.h>
#include <MVS/DepthMap.h>
#include <CGAL/Number_types/internal/Exact_type_selector.h>
#include <jni.h>
#include <android/log.h>
#include <sys/resource.h>
#include <chrono>
#include <fstream>
#include <mutex>
#include <stdexcept>
#include <cstdlib>
#ifndef _USE_OPENMP
#error "Android OpenMVS requires bounded OpenMP parallelism"
#endif
#include <omp.h>
#include "refinement_bounds.h"
#include "mobile_surface_mesh.h"
#include "texture_export_validation.h"
#include "openmvs_target_budget.h"

namespace {
static_assert(CGAL::internal::Default_exact_nt_backend == CGAL::internal::BOOST_BACKEND,
              "The Android prototype requires CGAL's exact Boost backend");
std::mutex engineMutex;
std::mutex statusMutex;
std::string denseOutput;
int densePass=-2, densePermille=0, denseFusionPass=1;
size_t denseCompleted=0;
void writeStatus(const std::string& output, const std::string& json) {
    // Readers see either complete old JSON or complete new JSON.
    const auto pending=output+"/openmvs_status.tmp";
    { std::ofstream out(pending);out<<json; }
    std::rename(pending.c_str(),(output+"/openmvs_status.json").c_str());
}
// Configure before the first OpenMP API call. The process-wide limit also bounds
// teams entered from OpenMVS's explicit worker threads; omp_set_num_threads alone
// only changes the calling thread's setting. Avoid idle spin on a mobile CPU.
struct MobileParallelRuntime {
    MobileParallelRuntime() {
        setenv("OMP_NUM_THREADS", "2", 1);
        setenv("OMP_THREAD_LIMIT", "2", 1);
        setenv("OMP_MAX_ACTIVE_LEVELS", "1", 1);
        setenv("OMP_WAIT_POLICY", "PASSIVE", 1);
        setenv("KMP_BLOCKTIME", "0", 1);
    }
} mobileParallelRuntime;
template<class T> void put(std::ostream& out, const T& value) {
    out.write(reinterpret_cast<const char*>(&value), sizeof(T));
}
void checkpoint(const std::string& output, const char* phase) {
    __android_log_print(ANDROID_LOG_INFO, "StructuraOpenMVS", "Phase: %s", phase);
    std::lock_guard<std::mutex> lock(statusMutex);
    denseOutput=std::string(phase)=="dense" ? output : "";
    densePass=-2;denseCompleted=0;densePermille=0;
    denseFusionPass=1+int(MVS::OPTDENSE::nEstimationGeometricIters)+
        int((MVS::OPTDENSE::nOptimize & MVS::OPTDENSE::ADJUST_FILTER)!=0);
    writeStatus(output,std::string("{\"phase\":\"")+phase+"\"}");
}
void saveGeometry(MVS::Scene& scene, const std::string& output) {
    scene.mesh.ComputeNormalVertices();
    std::ofstream out(output + "/photo_mesh.stm1", std::ios::binary);
    put(out, uint32_t(0x53544d31)); put(out, uint32_t(scene.mesh.vertices.size()));
    put(out, uint32_t(scene.mesh.faces.size() * 3)); put(out, uint32_t(3));
    for (const auto& p : scene.mesh.vertices) { put(out, float(p.x)); put(out, float(p.y)); put(out, float(p.z)); }
    for (const auto& n : scene.mesh.vertexNormals) { put(out, float(n.x)); put(out, float(n.y)); put(out, float(n.z)); }
    // Comparison mesh is neutral; sharp photo detail belongs to the exported UV texture.
    for (size_t i=0; i<scene.mesh.vertices.size(); ++i) put(out, uint32_t(0xffb8b8b8));
    for (const auto& f : scene.mesh.faces) { put(out, f.x); put(out, f.y); put(out, f.z); }
    if (!out) throw std::runtime_error("Cannot write OpenMVS comparison mesh");
}
void saveCloud(const MVS::PointCloud& points, const std::string& output) {
    std::ofstream cloud(output + "/photo_cloud.stc1", std::ios::binary);
    const bool colored = points.colors.size() == points.points.size();
    put(cloud, uint32_t(0x53544331)); put(cloud, uint32_t(points.points.size())); put(cloud, uint32_t(colored?1:0));
    for (const auto& p : points.points) { put(cloud, float(p.x)); put(cloud, float(p.y)); put(cloud, float(p.z)); }
    if (colored) for (const auto& c : points.colors) {
        const uint32_t rgba = 0xff000000u | (uint32_t(c.b)<<16) | (uint32_t(c.g)<<8) | uint32_t(c.r);
        put(cloud, rgba);
    }
    if (!cloud) throw std::runtime_error("Cannot write OpenMVS dense points");
}

void run(const std::string& output, int resolution, bool refine, bool restoreUnrefined = false, bool mobileSurface = false) {
    std::lock_guard<std::mutex> lock(engineMutex);
    if (resolution < 320 || resolution > 1920) throw std::runtime_error("Invalid OpenMVS resolution budget");
    auto started = std::chrono::steady_clock::now();
    SEACAVE::g_strWorkingFolder = output + "/";
    SEACAVE::g_strWorkingFolderFull = output + "/";
    OPEN_LOG(); OPEN_LOGFILE((output+"/openmvs.log").c_str());
    const int previousCvThreads=cv::getNumThreads();
    cv::setNumThreads(2);
    struct Cleanup {
        int cvThreads;
        ~Cleanup() { MVS::Finalize(); cv::setNumThreads(cvThreads); CLOSE_LOGFILE(); CLOSE_LOG(); }
    } cleanup{previousCvThreads};
    MVS::Initialize("StructuraOpenMVS", 2, 0);
    omp_set_dynamic(0);
    omp_set_max_active_levels(1);
    __android_log_print(ANDROID_LOG_INFO, "StructuraOpenMVS",
                       "OpenMP enabled; max threads: %d; thread limit: %d; nested teams disabled",
                       omp_get_max_threads(), omp_get_thread_limit());
    MVS::OPTDENSE::init(); MVS::OPTDENSE::update();
    MVS::OPTDENSE::nResolutionLevel = 0;
    MVS::OPTDENSE::nMaxResolution = resolution;
    MVS::OPTDENSE::nMinResolution = std::min(640, resolution);
    MVS::OPTDENSE::nSubResolutionLevels = 2;
    MVS::OPTDENSE::nNumViews = 5;
    // The absolute desktop overlap score scales with sparse track density.
    // Mobile inputs have fewer verified tracks: retain the relative score,
    // angle/area filters and depth consistency rather than rejecting every pair.
    MVS::OPTDENSE::fViewMinScore = 0.f;
    MVS::OPTDENSE::nMinViewsFuse = 2;
    MVS::OPTDENSE::nEstimateColors = 2;
    MVS::OPTDENSE::nEstimateNormals = 2;
    MVS::OPTDENSE::nOptimize = 1; // remove speckles; do not fill depth gaps
    MVS::OPTDENSE::nIpolGapSize = 0;
    MVS::OPTDENSE::bRemoveDmaps = false;
    checkpoint(output, "loading");
    // Retain a bounded two-worker budget across stages. Increasing CPU workers
    // heated the test phone without a useful speedup; avoid that quality-neutral
    // but thermally expensive change.
    MVS::Scene scene(2);
    if (!scene.LoadInterface((output+"/scene.mvs").c_str())) throw std::runtime_error("Cannot load calibrated OpenMVS scene");
    const auto sparsePoints = scene.pointcloud.points.size();
    // Record the native overlap scores before estimation. Restore each list so
    // DenseReconstruction can also populate its own sparse depth seed arrays.
    std::ofstream viewReport(output+"/view_selection.json");
    viewReport<<"[";
    for(size_t i=0;i<scene.images.size();++i) {
        SEACAVE::IndexArr points;
        const bool usable=scene.SelectNeighborViews(i,points,2,2,FD2R(MVS::OPTDENSE::fOptimAngle),1);
        auto& neighbors=scene.images[i].neighbors;
        MVS::Scene::FilterNeighborViews(neighbors,MVS::OPTDENSE::fMinArea,.2f,3.2f,
            FD2R(MVS::OPTDENSE::fMinAngle),FD2R(MVS::OPTDENSE::fMaxAngle),MVS::OPTDENSE::nMaxViews);
        if(i)viewReport<<",";
        viewReport<<"{\"image\":"<<i<<",\"sharedPoints\":"<<points.size()
                  <<",\"neighbors\":"<<neighbors.size()<<",\"usable\":"<<(usable?"true":"false")
                  <<",\"bestScore\":"<<(neighbors.empty()?0:neighbors.First().score)
                  <<",\"absoluteScoreFloor\":"<<MVS::OPTDENSE::fViewMinScore<<"}";
        neighbors.clear();
    }
    viewReport<<"]";viewReport.close();
    checkpoint(output, "dense");
    const auto denseStarted = std::chrono::steady_clock::now();
    size_t densePoints = 0;
    structura::TargetBudget targetBudget;
    structura::DepthSelection depthSelection;
    if (!restoreUnrefined && !mobileSurface) {
      depthSelection=structura::selectDepthReferences(scene);
      __android_log_print(ANDROID_LOG_INFO,"StructuraOpenMVS","Depth references %zu/%zu; target two-view support %.5f; three-view support %.5f",
          depthSelection.references,scene.images.size(),depthSelection.twoViewCoverage,depthSelection.threeViewCoverage);
      targetBudget=structura::prepareVolumeMasks(scene,output);
      if (targetBudget.masks) MVS::OPTDENSE::nIgnoreMaskLabel=0;
      if (!scene.DenseReconstruction(0, true, 0) || scene.pointcloud.points.size()<100)
          throw std::runtime_error("OpenMVS could not recover sufficient multi-view depth");
      // Texture visibility uses complete original photos, independently of the
      // depth-computation mask. The geometry still uses the exact capture ROI.
      MVS::OPTDENSE::nIgnoreMaskLabel=-1;
      scene.pointcloud.Save((output+"/dense.ply").c_str());
    // ReconstructMesh releases the input cloud; persist points before that stage.
      densePoints=scene.pointcloud.points.size();
      saveCloud(scene.pointcloud, output);
    } else {
      uint32_t header[3]{};
      std::ifstream cloud(output+"/photo_cloud.stc1", std::ios::binary);
      cloud.read(reinterpret_cast<char*>(header), sizeof(header));
      if (!cloud || header[0] != 0x53544331) throw std::runtime_error("Invalid preserved dense cloud");
      densePoints = header[1];
    }
    const auto meshStarted = std::chrono::steady_clock::now();
    checkpoint(output, "mesh");
    if (mobileSurface) {
      structura::loadMobileGeometry(scene.mesh, output);
    } else if (restoreUnrefined) {
      if (!scene.mesh.Load((output+"/unrefined.ply").c_str()) || scene.mesh.faces.empty())
        throw std::runtime_error("Cannot load preserved unrefined geometry");
    } else {
      if (!scene.ReconstructMesh(2, true, true) || scene.mesh.faces.empty())
          throw std::runtime_error("OpenMVS could not reconstruct a surface");
      scene.mesh.Save((output+"/unrefined.ply").c_str());
    }
    depthSelection.restore(scene); // all original calibrated photos for texture
    const auto cornerCleanup=mobileSurface ? structura::LongFaceCleanup{} : structura::removeStretchedFaces(scene.mesh);
    structura::RefinementBounds originalBounds;
    for (const auto& p : scene.mesh.vertices) originalBounds.add(p.x, p.y, p.z);
    bool refinementRejected = false;
    size_t escapedVertices = 0;
    const auto refineStarted = std::chrono::steady_clock::now();
    if (refine && !restoreUnrefined && !mobileSurface) {
        checkpoint(output, "refine");
        if (!scene.RefineMesh(1, 640, 5, 1.f, 0, 1, 64, 2, .5f, 0, .2f, .9f, 45.05f, 0.f, 1))
            throw std::runtime_error("OpenMVS mesh refinement failed");
        for (const auto& p : scene.mesh.vertices)
            if (!originalBounds.containsRefined(p.x, p.y, p.z)) ++escapedVertices;
        if (escapedVertices) {
            refinementRejected = true;
            __android_log_print(ANDROID_LOG_WARN, "StructuraOpenMVS",
                "Rejected stretched refinement: %zu escaped vertices; restoring unrefined geometry", escapedVertices);
            scene.mesh.Release();
            if (!scene.mesh.Load((output+"/unrefined.ply").c_str()))
                throw std::runtime_error("Cannot restore geometry after rejected refinement");
        }
    }
    saveGeometry(scene, output);
    // A texture failure must not hide geometry that has already completed.
    {
      std::ofstream report(output+"/photo_report.json");
      report << "{\"provider\":\"OpenMVS-2.3.0-Android\",\"onDevice\":true,\"clinicalValidated\":false,"
             << "\"points\":"<<densePoints<<",\"vertices\":"<<scene.mesh.vertices.size()
             << ",\"triangles\":"<<scene.mesh.faces.size()<<",\"geometryAvailable\":true,\"textureAvailable\":false,"
             << "\"mobileSurface\":"<<(mobileSurface?"true":"false")<<"}";
      if(!report)throw std::runtime_error("Cannot checkpoint completed geometry");
    }
    const auto textureStarted = std::chrono::steady_clock::now();
    checkpoint(output, "texture");
    if (!scene.TextureMesh(0, 640, 0, .06f, .3f, true, true, 0, 3, SEACAVE::Pixel8U(128,128,128), .5f, -1, 2048)
        || !scene.mesh.HasTexture()) throw std::runtime_error("OpenMVS photo texture failed; geometry is preserved for review");
    structura::prepareTextureExport(scene.mesh);
    // Preserve per-face UVs for the application's preview without changing topology.
    std::ofstream uv(output+"/photo_uv.suv1",std::ios::binary);
    put(uv,uint32_t(0x31565553)); put(uv,uint32_t(scene.mesh.faces.size()));
    put(uv,uint32_t(scene.mesh.texturesDiffuse.size()));
    const bool perVertex=scene.mesh.HasTextureCoordinatesPerVertex();
    for(size_t f=0;f<scene.mesh.faces.size();++f)for(int c=0;c<3;++c) {
        const auto index=perVertex?scene.mesh.faces[f][c]:f*3+c;
        const auto& coord=scene.mesh.faceTexcoords[index];put(uv,float(coord.x));put(uv,float(coord.y));
    }
    for(size_t f=0;f<scene.mesh.faces.size();++f)put(uv,uint32_t(scene.mesh.faceTexindices.empty()?0:scene.mesh.faceTexindices[f]));
    uv.close();
    if(!uv)throw std::runtime_error("Cannot write photo UV mapping");
    for(size_t i=0;i<scene.mesh.texturesDiffuse.size();++i)
        if(!cv::imwrite(output+"/atlas-"+std::to_string(i)+".png",scene.mesh.texturesDiffuse[i]))
            throw std::runtime_error("Cannot write photo atlas");
    if (!scene.mesh.Save((output+"/textured.obj").c_str()) || !scene.mesh.Save((output+"/textured.glb").c_str()))
        throw std::runtime_error("OpenMVS textured export failed");
    struct rusage usage{}; getrusage(RUSAGE_SELF, &usage);
    const double seconds = std::chrono::duration<double>(std::chrono::steady_clock::now()-started).count();
    const double denseSeconds = std::chrono::duration<double>(meshStarted-denseStarted).count();
    const double meshSeconds = std::chrono::duration<double>(refineStarted-meshStarted).count();
    const double refineSeconds = std::chrono::duration<double>(textureStarted-refineStarted).count();
    const double textureSeconds = std::chrono::duration<double>(std::chrono::steady_clock::now()-textureStarted).count();
    std::ofstream report(output+"/photo_report.json");
    report << "{\"provider\":\"OpenMVS-2.3.0-Android\",\"onDevice\":true,\"clinicalValidated\":false,"
           << "\"frames\":" << scene.images.size() << ",\"sparsePoints\":" << sparsePoints
           << ",\"points\":" << densePoints << ",\"vertices\":" << scene.mesh.vertices.size()
           << ",\"triangles\":" << scene.mesh.faces.size() << ",\"textureAtlases\":" << unsigned(scene.mesh.texturesDiffuse.size())
           << ",\"seconds\":" << seconds << ",\"processPeakRssKiB\":" << usage.ru_maxrss
           << ",\"denseSeconds\":" << denseSeconds << ",\"meshSeconds\":" << meshSeconds
           << ",\"refineSeconds\":" << refineSeconds << ",\"textureSeconds\":" << textureSeconds
           << ",\"maxImageResolution\":" << resolution << ",\"maxThreads\":"<<scene.nMaxThreads<<",\"opencvThreads\":2,\"openMpEnabled\":true,\"openMpThreads\":" << omp_get_max_threads()
           << ",\"depthVolumeMasks\":"<<targetBudget.masks<<",\"depthActivePixelRatio\":"<<targetBudget.activePixelRatio
           << ",\"depthReferenceFrames\":"<<depthSelection.references<<",\"targetSparseTracks\":"<<depthSelection.targetTracks
           << ",\"allTargetSparseTracks\":"<<depthSelection.allTargetTracks<<",\"depthAnchorMinOriginalViews\":4,\"depthAnchorMinTrackShare\":0.6,\"fullPipelineVersion\":\"stable-anchors-v3\""
           << ",\"targetTwoViewCoverage\":"<<depthSelection.twoViewCoverage<<",\"targetThreeViewCoverage\":"<<depthSelection.threeViewCoverage
           << ",\"removedStretchedFaces\":"<<cornerCleanup.removed<<",\"stretchedEdgeThresholdMeters\":"<<cornerCleanup.threshold
           << ",\"refineMesh\":" << (refine?"true":"false")
           << ",\"refinementRejected\":" << (refinementRejected?"true":"false")
           << ",\"refinementEscapedVertices\":" << escapedVertices
           << ",\"restoredUnrefinedGeometry\":" << (restoreUnrefined?"true":"false")
           << ",\"geometryAvailable\":true,\"textureAvailable\":true,\"mobileSurface\":" << (mobileSurface?"true":"false")
           << ",\"textureInference\":\"equivalentBoundedPotts\""
           << ",\"viewMinScore\":" << MVS::OPTDENSE::fViewMinScore
           << ",\"viewMinScoreRatio\":" << MVS::OPTDENSE::fViewMinScoreRatio
           << ",\"minViewsFuse\":" << MVS::OPTDENSE::nMinViewsFuse
           << ",\"depthGapFill\":false,\"surfaceExtraction\":\"OpenMVSGraphCut\",\"cgalExactBackend\":\"BoostMultiprecision\",\"comparisonMeshNeutral\":true}";
    if (!report) throw std::runtime_error("Cannot write OpenMVS report");
    checkpoint(output, "exported");
}
}
// Called only at actual upstream depth-map/consistency/fusion completion points.
// Percent is completed work units in this phase, not elapsed time or an ETA.
extern "C" void StructuraDepthProgress(int pass, size_t completed, size_t total) {
    std::lock_guard<std::mutex> lock(statusMutex);
    if(denseOutput.empty() || !total)return;
    const int index=pass<0 ? denseFusionPass : pass;
    if(densePass!=index) { densePass=index;denseCompleted=0; }
    if(completed==size_t(-1))++denseCompleted;else denseCompleted=completed;
    const double fraction=std::min(1.0,double(denseCompleted)/double(total));
    const int progress=std::min(999,int(1000.0*(index+fraction)/(denseFusionPass+1)));
    densePermille=std::max(densePermille,progress);
    writeStatus(denseOutput,"{\"phase\":\"dense\",\"completed\":"+std::to_string(densePermille)+
        ",\"total\":1000,\"workCompleted\":"+std::to_string(denseCompleted)+
        ",\"workTotal\":"+std::to_string(total)+",\"pass\":"+std::to_string(index)+"}");
}
extern "C" JNIEXPORT void JNICALL Java_com_scan3d_structura_OpenMvsReconstructor_verifyDepthProgressNative(
        JNIEnv* env, jclass, jstring directory) {
    const char* chars=env->GetStringUTFChars(directory,nullptr);if(!chars)return;
    std::string output(chars);env->ReleaseStringUTFChars(directory,chars);
    try {
        std::lock_guard<std::mutex> lock(engineMutex);
        MVS::OPTDENSE::init();MVS::OPTDENSE::update();
        const auto geometric=MVS::OPTDENSE::nEstimationGeometricIters;
        const auto optimize=MVS::OPTDENSE::nOptimize;
        MVS::OPTDENSE::nEstimationGeometricIters=2;MVS::OPTDENSE::nOptimize=1;
        checkpoint(output,"dense");
        for(int pass=0;pass<4;++pass) {
            const int actualPass=pass==3 ? -1 : pass;
            StructuraDepthProgress(actualPass,0,10);
            for(size_t done=1;done<=10;++done) {
                StructuraDepthProgress(actualPass,size_t(-1),10);
                const int expected=std::min(999,(pass*10+int(done))*25);
                if(densePermille!=expected)throw std::runtime_error("Incorrect completed-work percentage");
            }
        }
        MVS::OPTDENSE::nEstimationGeometricIters=geometric;MVS::OPTDENSE::nOptimize=optimize;
        std::lock_guard<std::mutex> statusLock(statusMutex);denseOutput.clear();
    } catch(const std::exception& e) { env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),e.what()); }
}
// Developer recovery of an already computed phone cloud. No depth/mesh rebuild.
extern "C" JNIEXPORT jint JNICALL Java_com_scan3d_structura_OpenMvsReconstructor_restoreDenseCloudNative(
        JNIEnv* env, jclass, jstring directory) {
    const char* chars=env->GetStringUTFChars(directory,nullptr);if(!chars)return 0;
    std::string output(chars);env->ReleaseStringUTFChars(directory,chars);
    try {
        std::lock_guard<std::mutex> lock(engineMutex);
        MVS::PointCloud points;
        if(!points.Load((output+"/dense.ply").c_str()) || points.points.size()<100)
            throw std::runtime_error("No preserved dense cloud to restore");
        saveCloud(points,output);
        return jint(points.points.size());
    } catch(const std::exception& e) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),e.what());return 0;
    }
}
extern "C" JNIEXPORT jstring JNICALL Java_com_scan3d_structura_OpenMvsReconstructor_backendVersion(JNIEnv* env,jclass) {
    return env->NewStringUTF("OpenMVS-2.3.0-Android");
}
extern "C" JNIEXPORT void JNICALL Java_com_scan3d_structura_OpenMvsReconstructor_verifyTextureExportNative(
        JNIEnv* env, jclass, jstring directory) {
    const char* chars=env->GetStringUTFChars(directory,nullptr);if(!chars)return;
    const std::string output(chars);env->ReleaseStringUTFChars(directory,chars);
    try {
        std::lock_guard<std::mutex> lock(engineMutex);
        for (int atlases : {1,2}) {
            MVS::Mesh mesh;
            mesh.vertices.emplace_back(0.f,0.f,0.f);mesh.vertices.emplace_back(.1f,0.f,0.f);
            mesh.vertices.emplace_back(.1f,.1f,0.f);mesh.vertices.emplace_back(0.f,.1f,0.f);
            mesh.faces.emplace_back(0,1,2);mesh.faces.emplace_back(0,2,3);
            for (int face=0;face<2;++face) {
                mesh.faceTexcoords.emplace_back(1.f,1.f);
                mesh.faceTexcoords.emplace_back(30.f,1.f);
                mesh.faceTexcoords.emplace_back(1.f,30.f);
            }
            for (int i=0;i<atlases;++i) mesh.texturesDiffuse.emplace_back(32,32).memset(128);
            if(atlases==2) {mesh.faceTexindices.emplace_back(0);mesh.faceTexindices.emplace_back(1);}
            const auto prefix=output+"/atlas"+std::to_string(atlases);
            // Exercise the upstream implicit single-atlas representation directly.
            if(!mesh.Save((prefix+".obj").c_str()))throw std::runtime_error("Fixture OBJ export failed");
            structura::prepareTextureExport(mesh);
            if(!mesh.Save((prefix+".glb").c_str()))throw std::runtime_error("Fixture GLB export failed");
            mesh.faceTexindices[0]=atlases;
            bool rejected=false;
            try{structura::prepareTextureExport(mesh);}catch(const std::runtime_error&){rejected=true;}
            if(!rejected)throw std::runtime_error("Invalid atlas was not rejected");
        }
    }catch(const std::exception& e){env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),e.what());}
}
// On-device geometry, view-selection safety and actual depth-score regressions.
extern "C" JNIEXPORT void JNICALL Java_com_scan3d_structura_OpenMvsReconstructor_verifyTargetBudgetNative(JNIEnv* env,jclass) {
    try {
        std::lock_guard<std::mutex> lock(engineMutex);
        if(structura::stableAnchorsSupportSelection(725,1780) ||
           !structura::stableAnchorsSupportSelection(7142,9424))
            throw std::runtime_error("Sparse tt capture must retain all depth references");
        MVS::Scene sparseScene(2);
        sparseScene.obb=SEACAVE::OBB3f(SEACAVE::OBB3f::MATRIX::Identity(),
            SEACAVE::OBB3f::POINT(-1.f,-1.f,-1.f),SEACAVE::OBB3f::POINT(1.f,1.f,1.f));
        sparseScene.nCalibratedImages=60;sparseScene.images.resize(60);
        for(size_t i=0;i<60;++i) {
            sparseScene.images[i].poseID=i;
            const double angle=i*2.*3.141592653589793/60.;
            sparseScene.images[i].camera.C=SEACAVE::Point3(2*std::cos(angle),2*std::sin(angle),0);
        }
        for(size_t i=0;i<300;++i) {
            sparseScene.pointcloud.points.emplace_back(0.f,0.f,0.f);
            auto& views=sparseScene.pointcloud.pointViews.emplace_back();
            if(i<100)for(uint32_t v:{0u,15u,30u,45u})views.push_back(v);
            else {views.push_back(i%59);views.push_back(i%59+1);}
        }
        const auto fallback=structura::selectDepthReferences(sparseScene);
        if(fallback.references!=60 || !fallback.originalPoses.empty() ||
           sparseScene.pointcloud.points.size()!=300 || sparseScene.nCalibratedImages!=60)
            throw std::runtime_error("Weak-anchor fallback changed sparse evidence");
        for(size_t i=0;i<60;++i)if(sparseScene.images[i].poseID!=i)
            throw std::runtime_error("Weak-anchor fallback changed original image validity");
        MVS::Image image; image.width=640; image.height=480;
        image.camera.K=SEACAVE::Matrix3x3::IDENTITY;
        image.camera.K(0,0)=image.camera.K(1,1)=400;
        image.camera.K(0,2)=319.5;image.camera.K(1,2)=239.5;
        image.camera.R=SEACAVE::Matrix3x3::IDENTITY; image.camera.C=SEACAVE::Point3(0,0,0);
        SEACAVE::OBB3f box(SEACAVE::OBB3f::MATRIX::Identity(),
            SEACAVE::OBB3f::POINT(-.1f,-.1f,.9f),SEACAVE::OBB3f::POINT(.1f,.1f,1.1f));
        const auto mask=structura::projectedVolumeMask(image,box);
        if (!mask.at<uint16_t>(240,320) || mask.at<uint16_t>(0,0) || cv::countNonZero(mask)>=mask.total())
            throw std::runtime_error("Projected ROI mask does not isolate the visible capture volume");
        // Every projected point of the volume must survive, including corners.
        for(float x:{-.1f,0.f,.1f})for(float y:{-.1f,0.f,.1f})for(float z:{.9f,1.f,1.1f}) {
            const auto p=image.camera.ProjectPoint(SEACAVE::Point3(x,y,z));
            if(!mask.at<uint16_t>(int(std::round(p.y)),int(std::round(p.x))))
                throw std::runtime_error("ROI projection clipped a measured volume point");
        }
        box.m_pos.z()=0;
        if(cv::countNonZero(structura::projectedVolumeMask(image,box))!=mask.total())
            throw std::runtime_error("Near-plane ROI must safely retain the full image");
        MVS::Mesh mesh;
        for(int y=0;y<20;++y)for(int x=0;x<20;++x)mesh.vertices.emplace_back(x*.001f,y*.001f,0.f);
        for(int y=0;y<19;++y)for(int x=0;x<19;++x) {
            int a=y*20+x;mesh.faces.emplace_back(a,a+1,a+20);mesh.faces.emplace_back(a+1,a+21,a+20);
        }
        mesh.vertices.emplace_back(.2f,0.f,0.f);mesh.faces.emplace_back(0,1,400);
        const auto original=mesh.vertices;
        const auto cleaned=structura::removeStretchedFaces(mesh);
        if(cleaned.removed!=1 || mesh.faces.size()!=722 || mesh.vertices.size()!=400)
            throw std::runtime_error("Extreme-edge cleanup removed supported geometry");
        for(size_t i=0;i<400;++i)if(mesh.vertices[i]!=original[i])
            throw std::runtime_error("Extreme-edge cleanup moved measured coordinates");
        MVS::OPTDENSE::init();MVS::OPTDENSE::update();
        MVS::DepthData data;data.dMin=.5f;data.dMax=2.f;
        data.depthMap.create(64,64);data.normalMap.create(64,64);data.confMap.create(64,64);
        for(int i=0;i<5;++i) {
            auto& view=data.images.emplace_back();view.scale=1;
            view.camera=image.camera;
            view.camera.K(0,0)=view.camera.K(1,1)=75;
            view.camera.K(0,2)=view.camera.K(1,2)=31.5;
            view.camera.C.x=i*.012;
            view.image.create(64,64);
            for(int y=0;y<64;++y)for(int x=0;x<64;++x)
                view.image(y,x)=float(((x*13+y*17+i*3)%101)/101.);
        }
        for(auto& view:data.images)view.Init(data.images[0].camera);
        volatile SEACAVE::Thread::safe_t index=-1;
        MVS::DepthEstimator::WeightMap weights;weights.resize(64*64);
        MVS::DepthEstimator::MapRefArr coordinates;
        MVS::DepthEstimator estimator(0,data,index,weights,coordinates);
        estimator.lowResDepthMap.create(64,64);estimator.lowResDepthMap.setTo(1.f);
        size_t verified=0;
        for(int y=12;y<52;y+=4)for(int x=12;x<52;x+=4) {
            if(!estimator.PreparePixelPatch(SEACAVE::ImageRef(x,y)) || !estimator.FillPixelPatch())continue;
            estimator.neighborsClose.clear();
            for(int n=0;n<4;++n) {
                const MVS::Normal normal(.01f*n,.02f*n,-std::sqrt(1.f-.0005f*n*n));
                estimator.neighborsClose.emplace_back(MVS::DepthEstimator::NeighborEstimate{
                    1.f+.01f*n,normal,SEACAVE::Cast<float>(estimator.image0.camera.TransformPointI2C(SEACAVE::Point3(x+n,y,1.f+.01f*n)))});
            }
            for(int h=0;h<100;++h) {
                const float depth=.7f+h*.006f;
                const float nx=(h%7-3)*.01f,ny=(h%5-2)*.02f;
                const MVS::Normal normal(nx,ny,-std::sqrt(1-nx*nx-ny*ny));
                estimator.InitPlane(depth,normal);
                estimator.reuseScoreFactors=false;
                const float originalScore=estimator.ScorePixel(depth,normal);
                estimator.reuseScoreFactors=true;
                const float cachedScore=estimator.ScorePixel(depth,normal);
                if(std::memcmp(&originalScore,&cachedScore,sizeof(float)))
                    throw std::runtime_error("Cached multi-view depth score changed its numeric result");
                ++verified;
            }
        }
        if(verified<10000)throw std::runtime_error("Insufficient numerical depth-score fixtures");
        __android_log_print(ANDROID_LOG_INFO,"StructuraOpenMVS","Verified %zu bitwise-identical cached/reference multi-view depth scores",verified);
    }catch(const std::exception& e){env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),e.what());}
}

// Small runtime verification: prove the APK executes a bounded parallel team,
// not merely that the compiler accepted OpenMP flags. No reconstruction/files.
extern "C" __attribute__((visibility("default"))) void structura_openmp_runtime_info(int* values) {
    omp_set_num_threads(2);
    omp_set_dynamic(0);
    int threads = 0;
    long long sum = 0;
    #pragma omp parallel reduction(+:sum)
    {
        #pragma omp single
        threads = omp_get_num_threads();
        #pragma omp for
        for (int i = 0; i < 10000; ++i) sum += i;
    }
    values[0] = threads;
    values[1] = omp_get_thread_limit();
    values[2] = int(sum);
}
extern "C" JNIEXPORT jintArray JNICALL Java_com_scan3d_structura_OpenMvsReconstructor_parallelRuntimeInfo(JNIEnv* env,jclass) {
    jint values[3];
    structura_openmp_runtime_info(values);
    jintArray result = env->NewIntArray(3);
    if(result) env->SetIntArrayRegion(result, 0, 3, values);
    return result;
}
extern "C" JNIEXPORT void JNICALL Java_com_scan3d_structura_OpenMvsReconstructor_runNative(
        JNIEnv* env, jclass, jstring directory, jint resolution, jboolean refine, jboolean restoreUnrefined, jboolean mobileSurface) {
    const char* chars = env->GetStringUTFChars(directory, nullptr);
    if (!chars) return;
    std::string output(chars); env->ReleaseStringUTFChars(directory, chars);
    try { run(output, resolution, refine, restoreUnrefined, mobileSurface); }
    catch (const std::exception& e) {
        std::ofstream(output+"/openmvs_error.txt") << e.what();
        __android_log_print(ANDROID_LOG_ERROR, "StructuraOpenMVS", "%s", e.what());
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
    }
}
