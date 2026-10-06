// Compile with MSVC: cl /std:c++17 /EHsc test/native_mesher_test.cpp
// This includes the production fusion, extraction and STM1 encoder, without JNI.
#define STRUCTURA_MESHER_TEST
#include "../android/app/src/main/cpp/mesher.cpp"
#include "../android/app/src/main/cpp/surface_mesher.cpp"
#include <cassert>
#include <cstring>
#include <iostream>
#include <fstream>

static uint32_t u32(const std::vector<uint8_t>& blob, size_t offset) {
    uint32_t value;
    std::memcpy(&value, blob.data() + offset, sizeof(value));
    return value;
}

int main(int argc, char** argv) {
    // Measured faces of a 40 x 30 x 40 cm box on a horizontal support plane.
    std::vector<float> points, origins;
    auto sample = [&](float x, float y, float z, float ox, float oy, float oz) {
        points.insert(points.end(), {x, y, z});
        origins.insert(origins.end(), {ox, oy, oz});
    };
    for (int a = 0; a <= 40; ++a) {
        for (int b = 0; b <= 30; ++b) {
            const float u = a * 0.01f, v = b * 0.01f;
            sample(u, v, 0, u, v, -1);
            sample(u, v, 0.4f, u, v, 1.4f);
            sample(0, v, u, -1, v, u);
            sample(0.4f, v, u, 1.4f, v, u);
        }
        for (int b = 0; b <= 40; ++b) {
            sample(a * 0.01f, 0.3f, b * 0.01f, a * 0.01f, 1.3f, b * 0.01f);
        }
    }
    for (int x = -15; x <= 55; ++x) {
        for (int z = -15; z <= 55; ++z) {
            if (x > 0 && x < 40 && z > 0 && z < 40) continue;
            sample(x * 0.01f, 0, z * 0.01f, x * 0.01f, 1, z * 0.01f);
        }
    }
    activeMesher = new TSDFVolume(-0.15f, 0.55f, 0, 0.3f, -0.15f, 0.55f, 0.02f);
    activeMesher->addPointsAsTSDF(points.data(), static_cast<int>(points.size() / 3), origins.data());
    const auto blob = extractMeshBlob();
    assert(u32(blob, 0) == 0x53544D31);
    const auto vertices = u32(blob, 4), indices = u32(blob, 8);
    assert(vertices > 100 && indices > 300 && indices % 3 == 0);
    assert(blob.size() == 16 + vertices * 24 + indices * 4);
    const size_t indexOffset = 16 + vertices * 24;
    for (uint32_t i = 0; i < indices; i += 3) {
        const auto a = u32(blob, indexOffset + i * 4);
        const auto b = u32(blob, indexOffset + (i + 1) * 4);
        const auto c = u32(blob, indexOffset + (i + 2) * 4);
        assert(a < vertices && b < vertices && c < vertices);
        if (a == b || b == c || a == c) {
            std::cerr << "Degenerate triangle in production STM1 index buffer\n";
            return 1;
        }
    }
    std::cout << "Box on plane: " << vertices << " vertices, " << indices / 3
              << " nondegenerate triangles, valid STM1 layout\n";
    if (argc > 1) {
        std::ofstream output(argv[1], std::ios::binary);
        output.write(reinterpret_cast<const char*>(blob.data()), blob.size());
        assert(output.good());
    }
}
