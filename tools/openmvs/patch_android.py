"""Small, checked compatibility patches applied only to the pinned build checkout."""
import argparse
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument("source", type=Path)
args = parser.parse_args()

def replace(relative, before, after):
    path = args.source / relative
    text = path.read_text(encoding="utf-8")
    if after in text:
        return
    if before not in text:
        raise RuntimeError(f"Pinned source changed; cannot apply Android patch: {relative}")
    path.write_text(text.replace(before, after), encoding="utf-8", newline="\n")

replace("libs/Common/Config.h", "#if __x86_64__ || __ppc64__", "#if __x86_64__ || __ppc64__ || __aarch64__")
# Upstream's desktop exception hook terminates the entire process. JNI needs a
# recoverable failure so a bad reconstruction does not terminate the camera app.
replace("libs/Common/Common.cpp", "exit(EXIT_FAILURE);", "throw std::runtime_error(e.what()); // Android JNI: recoverable reconstruction failure")
replace("libs/Common/Common.cpp", '#include "Common.h"', '#include "Common.h"\n#include <stdexcept> // Android JNI exception hook')
replace("libs/Common/EventQueue.cpp", "uint_t EventQueue::GetSize() const", "SEACAVE::uint_t EventQueue::GetSize() const")
# Bionic exposes FILE as an incomplete type. The upstream console uses pointer
# increments only as an open/closed sentinel; use the actual stdin pointer.
replace("libs/Common/Log.cpp", "++m_fileIn;", "m_fileIn = stdin; // Android: FILE is opaque")
replace("libs/Common/Log.cpp", "--m_fileIn;", "m_fileIn = nullptr; // Android: close the console sentinel")
# Upstream 2.3 exports image files beside a GLB. A phone share must carry its
# texture in the GLB itself, using the same PNG encoder as the original writer.
replace("libs/MVS/Mesh.cpp", "ASSERT(!embedImages);", """if (embedImages) {
                std::vector<unsigned char> png;
                if (!cv::imencode(\".png\", cv::Mat(image->height, image->width, CV_8UC3, image->image.data()), png))
                    return false;
                image->uri = \"data:image/png;base64,\" + tinygltf::base64_encode(png.data(), static_cast<unsigned int>(png.size()));
                return true;
            } // Android: self-contained photo texture in GLB""")
replace("libs/MVS/Mesh.cpp", "const bool bEmbedImages(false), bEmbedBuffers(true), bPrettyPrint(true);",
        "const bool bEmbedImages(bBinary), bEmbedBuffers(true), bPrettyPrint(true); // Android: portable GLB")
# TextureMesh removes atlas IDs for a single atlas; SaveOBJ must honour that
# upstream representation instead of dereferencing an empty array (SIGSEGV).
replace("libs/MVS/Mesh.cpp", "const auto texIdx = faceTexindices[idxFace];",
        "const auto texIdx = faceTexindices.empty() ? TexIndex(0) : faceTexindices[idxFace]; // Android: implicit single atlas")

# Texture selection uses the Potts model (same nonzero label costs zero;
# every other pair costs MaxEnergy). Evaluate each source potential once,
# rather than once per destination label. This keeps the original labels,
# visibility tests, convergence policy and data/smoothness objective.
replace("libs/Math/LBP.h", "FncSmoothCost fncSmoothCost;",
        "FncSmoothCost fncSmoothCost;\n\tbool boundedPotts = false; // Structura: exact mobile Potts messages")
replace("libs/Math/LBP.h", "fncSmoothCost = func;", "fncSmoothCost = func;\n\t\tboundedPotts = false;")
replace("libs/Math/LBP.h", "\tEnergyType ComputeEnergy() const {", """\tinline void SetSmoothCostBoundedPotts(FncSmoothCost func) {
        SetSmoothCost(func);
        boundedPotts = true;
    }

\tEnergyType ComputeEnergy() const {""")
replace("libs/Math/LBP.h", "\t\t\t\tfor (size_t j = 0; j < labels2.size(); ++j) {", """                // Structura: captures contain at most 160 calibrated images.
                // Out-of-range labels retain the generic inference path.
                if (boundedPotts &&
                    std::all_of(labels1.begin(), labels1.end(), [](LabelID l) { return l <= 160; }) &&
                    std::all_of(labels2.begin(), labels2.end(), [](LabelID l) { return l <= 160; })) {
                    EnergyType matching[161];
                    std::fill(matching, matching + 161, std::numeric_limits<EnergyType>::max());
                    EnergyType minimum = std::numeric_limits<EnergyType>::max();
                    for (size_t k = 0; k < labels1.size(); ++k) {
                        EnergyType potential = nodes[edge.nodeID1].dataCosts[k];
                        for (EdgeID incoming : nodes[edge.nodeID1].incomingEdges) {
                            const DirectedEdge& prior = edges[incoming];
                            if (prior.nodeID1 != edge.nodeID2) potential += prior.oldMsgs[k];
                        }
                        matching[labels1[k]] = std::min(matching[labels1[k]], potential);
                        minimum = std::min(minimum, potential);
                    }
                    for (size_t j = 0; j < labels2.size(); ++j) {
                        const LabelID label = labels2[j];
                        edge.newMsgs[j] = label == 0 ? minimum + MaxEnergy :
                            std::min(minimum + MaxEnergy, matching[label]);
                    }
                    continue;
                }
\t\t\t\tfor (size_t j = 0; j < labels2.size(); ++j) {""")
replace("libs/MVS/SceneTexture.cpp", "inference.SetSmoothCost(SmoothnessPotts);",
        "inference.SetSmoothCostBoundedPotts(SmoothnessPotts); // Structura: equivalent linear Potts messages")

# Marching-tetrahedra surfaces can have patch fans touching at a vertex without
# sharing a seam edge. Include every incident patch in the correction system,
# not only patches discovered from seam edges. Otherwise a parallel .at() call
# throws outside the JNI catch and aborts the reconstruction process.
replace("libs/MVS/SceneTexture.cpp", "\t// fill Tikhonov's Gamma matrix (regularization constraints)", """    // Structura: include point-touching patch fans in the correction system.
    FOREACH(f, faces) {
        const uint32_t patch = mapIdxPatch[components[f]];
        if (patch >= numPatches) continue;
        for (int corner=0; corner<3; ++corner) {
            auto& mapping = vertpatch2rows[faces[f][corner]];
            if (mapping.find(patch) == mapping.end()) mapping.emplace(patch, rowsX++);
        }
    }
\t// fill Tikhonov's Gamma matrix (regularization constraints)""")
replace("libs/MVS/SceneTexture.cpp", """\t\tVertexPatchIterator itV(patchIndices[v], seamVertices);
\t\twhile (itV.Next()) {
\t\t\tconst uint32_t idxPatch(itV);
\t\t\tif (idxPatch == numPatches)
\t\t\t\tcontinue;
\t\t\tconst MatIdx col(vertpatch2rows[v].at(idxPatch));""", """        for (const auto& mapping : vertpatch2rows[v]) {
            const uint32_t idxPatch = mapping.first;
            const MatIdx col = mapping.second;""")
replace("libs/MVS/SceneTexture.cpp", """\t\t\t\tVertexPatchIterator itVAdj(patchIndices[vAdj], seamVertices);
\t\t\t\twhile (itVAdj.Next()) {
\t\t\t\t\tconst uint32_t idxPatchAdj(itVAdj);
\t\t\t\t\tif (idxPatch == idxPatchAdj) {
\t\t\t\t\t\tconst MatIdx colAdj(vertpatch2rows[vAdj].at(idxPatchAdj));""", """                const auto adjacentMapping = vertpatch2rows[vAdj].find(idxPatch);
                if (adjacentMapping != vertpatch2rows[vAdj].end()) {
                    {
                        const MatIdx colAdj = adjacentMapping->second;""")

# Smoothness and depth-prior factors depend on the reference pixel/hypothesis,
# not the target view. Keep all NCC samples, iterations and geometric checks,
# and preserve the original multiply order. The reference switch is exercised
# by a phone regression fixture comparing actual ScorePixel outputs bitwise.
replace("libs/MVS/DepthMap.h", "\tPoint3 X0;", """    bool reuseScoreFactors = true;
    std::vector<Point2f> cachedSmoothFactors;
    bool cachedPriorValid = false;
    float cachedPriorFactor = 0, cachedPriorDelta = 0;
\tPoint3 X0;""")
smooth = """\tfor (const NeighborEstimate& neighbor: neighborsClose) {
\t\tASSERT(neighbor.depth > 0);
\t\t#if DENSE_SMOOTHNESS == DENSE_SMOOTHNESS_PLANE
\t\tconst float factorDepth(DENSE_EXP(SQUARE(plane.Distance(neighbor.X)/depth) * smoothSigmaDepth));
\t\t#else
\t\tconst float factorDepth(DENSE_EXP(SQUARE((depth-neighbor.depth)/depth) * smoothSigmaDepth));
\t\t#endif
\t\tconst float factorNormal(DENSE_EXP(SQUARE(ACOS(ComputeAngle(normal.ptr(), neighbor.normal.ptr()))) * smoothSigmaNormal));
\t\tscore *= (1.f - smoothBonusDepth * factorDepth) * (1.f - smoothBonusNormal * factorNormal);
\t}"""
replace("libs/MVS/DepthMap.cpp", smooth, """    if (reuseScoreFactors) {
        for (const auto& factors : cachedSmoothFactors)
            score *= (1.f - smoothBonusDepth * factors.x) * (1.f - smoothBonusNormal * factors.y);
    } else {
"""+smooth+"\n    }")
prior = """\tif (!lowResDepthMap.empty()) {
\t\tconst Depth d0 = lowResDepthMap(x0);
\t\tif (d0 > 0) {
\t\t\tconst float deltaDepth(MINF(DepthSimilarity(d0, depth), 0.5f));
\t\t\tconst float smoothSigmaDepth(-1.f / (1.f * 0.02f)); // 0.12: patch texture variance below 0.02 (0.12^2) is considered texture-less
\t\t\tconst float factorDeltaDepth(DENSE_EXP(normSq0 * smoothSigmaDepth));
\t\t\tscore = (1.f-factorDeltaDepth)*score + factorDeltaDepth*deltaDepth;
\t\t}
\t}"""
replace("libs/MVS/DepthMap.cpp", prior, """    if (reuseScoreFactors) {
        if (cachedPriorValid) score = (1.f-cachedPriorFactor)*score + cachedPriorFactor*cachedPriorDelta;
    } else {
"""+prior+"\n    }")
replace("libs/MVS/DepthMap.cpp", "float DepthEstimator::ScorePixel(Depth depth, const Normal& normal)\n{", """float DepthEstimator::ScorePixel(Depth depth, const Normal& normal)
{
    if (reuseScoreFactors) {
        #if DENSE_SMOOTHNESS != DENSE_SMOOTHNESS_NA
        cachedSmoothFactors.resize(neighborsClose.size());
        size_t idxFactor = 0;
        for (const NeighborEstimate& neighbor : neighborsClose) {
            #if DENSE_SMOOTHNESS == DENSE_SMOOTHNESS_PLANE
            const float factorDepth(DENSE_EXP(SQUARE(plane.Distance(neighbor.X)/depth) * smoothSigmaDepth));
            #else
            const float factorDepth(DENSE_EXP(SQUARE((depth-neighbor.depth)/depth) * smoothSigmaDepth));
            #endif
            const float factorNormal(DENSE_EXP(SQUARE(ACOS(ComputeAngle(normal.ptr(), neighbor.normal.ptr()))) * smoothSigmaNormal));
            cachedSmoothFactors[idxFactor++] = Point2f(factorDepth,factorNormal);
        }
        #endif
        cachedPriorValid = !lowResDepthMap.empty() && lowResDepthMap(x0)>0;
        if (cachedPriorValid) {
            const Depth d0 = lowResDepthMap(x0);
            cachedPriorDelta = MINF(DepthSimilarity(d0, depth), 0.5f);
            const float priorSigma(-1.f / (1.f * 0.02f));
            cachedPriorFactor = DENSE_EXP(normSq0 * priorSigma);
        }
    } // Structura: identical reference factors computed once per hypothesis
""")

# Report completed depth-map work to the Android adapter. This hook observes
# existing completion points; it changes no iterations, scores or geometry.
replace("libs/MVS/SceneDensify.cpp", "static void* DenseReconstructionEstimateTmp(void*);", """extern \"C\" void StructuraDepthProgress(int pass, size_t completed, size_t total);
static void* DenseReconstructionEstimateTmp(void*);""")
# Fusion functions appear before the estimate forward declarations.
replace("libs/MVS/SceneDensify.cpp", "void DepthMapsData::MergeDepthMaps(", """extern \"C\" void StructuraDepthProgress(int pass, size_t completed, size_t total);
void DepthMapsData::MergeDepthMaps(""")
replace("libs/MVS/SceneDensify.cpp", 'data.progress = new Util::Progress("Estimated depth-maps", data.images.GetSize());', '''data.progress = new Util::Progress("Estimated depth-maps", data.images.GetSize());
    StructuraDepthProgress(0, 0, data.images.GetSize());''')
replace("libs/MVS/SceneDensify.cpp", 'data.progress = new Util::Progress("Geometric-consistent estimated depth-maps", data.images.GetSize());', '''data.progress = new Util::Progress("Geometric-consistent estimated depth-maps", data.images.GetSize());
            StructuraDepthProgress(1+data.nEstimationGeometricIter, 0, data.images.GetSize());''')
replace("libs/MVS/SceneDensify.cpp", 'data.progress = new Util::Progress("Filtered depth-maps", data.images.GetSize());', '''data.progress = new Util::Progress("Filtered depth-maps", data.images.GetSize());
        StructuraDepthProgress(1+OPTDENSE::nEstimationGeometricIters, 0, data.images.GetSize());''')
replace("libs/MVS/SceneDensify.cpp", '''\t\t\tdata.progress->operator++();
\t\t\tbreak; }

\t\tcase EVT_CLOSE:''', '''\t\t\tdata.progress->operator++();
            StructuraDepthProgress(data.nEstimationGeometricIter < 0 ? 0 : 1+data.nEstimationGeometricIter,
                size_t(-1), data.images.GetSize());
\t\t\tbreak; }

\t\tcase EVT_CLOSE:''')
# Filter completion has another progress increment after saving adjusted depths.
replace("libs/MVS/SceneDensify.cpp", '''\t\t\tdata.progress->operator++();
\t\t\tbreak; }

\t\tcase EVT_FAIL:''', '''\t\t\tdata.progress->operator++();
            StructuraDepthProgress(1+OPTDENSE::nEstimationGeometricIters, size_t(-1), data.images.GetSize());
\t\t\tbreak; }

\t\tcase EVT_FAIL:''')
replace("libs/MVS/SceneDensify.cpp", '\tUtil::Progress progress(_T("Fused depth-maps"), connections.size());', '''\tUtil::Progress progress(_T("Fused depth-maps"), connections.size());
    StructuraDepthProgress(-1, 0, connections.size());''')
replace("libs/MVS/SceneDensify.cpp", '\t\tprogress.display(&connection-connections.data());', '''\t\tprogress.display(&connection-connections.data());
        StructuraDepthProgress(-1, size_t(&connection-connections.data())+1, connections.size());''')
replace("libs/MVS/SceneDensify.cpp", '\tUtil::Progress progress(_T("Merged depth-maps"), arrDepthData.size());', '''\tUtil::Progress progress(_T("Merged depth-maps"), arrDepthData.size());
    StructuraDepthProgress(-1, 0, arrDepthData.size());''')
replace("libs/MVS/SceneDensify.cpp", '\t\tprogress.display(idxImage+1);', '''\t\tprogress.display(idxImage+1);
        StructuraDepthProgress(-1, idxImage+1, arrDepthData.size());''')
