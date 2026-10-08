#pragma once
#include <cmath>
#include <stdexcept>

namespace structura {
// OpenMVS deliberately omits face atlas IDs when there is exactly one atlas.
// Some exporters still index that array. Materialize this valid implicit map,
// and reject incomplete maps before handing them to unchecked native writers.
template<class Mesh> void prepareTextureExport(Mesh& mesh) {
    const auto count = mesh.texturesDiffuse.size();
    if (!count || mesh.faces.empty()) throw std::runtime_error("Missing textured geometry");
    if (mesh.faceTexindices.empty() && count == 1) {
        mesh.faceTexindices.resize(mesh.faces.size());
        for (auto& index : mesh.faceTexindices) index = 0;
    }
    if (mesh.faceTexindices.size() != mesh.faces.size())
        throw std::runtime_error("Incomplete face atlas mapping");
    for (const auto index : mesh.faceTexindices)
        if (index >= count) throw std::runtime_error("Invalid face atlas index");
    if (mesh.faceTexcoords.empty() ||
        (mesh.faceTexcoords.size() != mesh.vertices.size() && mesh.faceTexcoords.size() != mesh.faces.size()*3))
        throw std::runtime_error("Incomplete photo UV mapping");
    for (const auto& uv : mesh.faceTexcoords)
        if (!std::isfinite(uv.x) || !std::isfinite(uv.y)) throw std::runtime_error("Invalid photo UV coordinate");
    for (const auto& face : mesh.faces)
        for (int c=0; c<3; ++c)
            if (face[c] >= mesh.vertices.size()) throw std::runtime_error("Invalid textured face index");
}
}
