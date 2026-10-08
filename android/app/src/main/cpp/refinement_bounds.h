#pragma once
#include <algorithm>
#include <cmath>
#include <limits>

namespace structura {
struct RefinementBounds {
    float minimum[3] = {INFINITY, INFINITY, INFINITY};
    float maximum[3] = {-INFINITY, -INFINITY, -INFINITY};
    void add(float x, float y, float z) {
        const float p[3] = {x, y, z};
        for (int i = 0; i < 3; ++i) {
            minimum[i] = std::min(minimum[i], p[i]);
            maximum[i] = std::max(maximum[i], p[i]);
        }
    }
    bool containsRefined(float x, float y, float z) const {
        const float p[3] = {x, y, z};
        // Allow small local corrections, never an unconstrained expansion of
        // the captured object. This is a deformation guard, not an accuracy test.
        for (int i = 0; i < 3; ++i) {
            const float margin = std::max(.002f, (maximum[i] - minimum[i]) * .02f);
            if (!std::isfinite(p[i]) || p[i] < minimum[i] - margin || p[i] > maximum[i] + margin)
                return false;
        }
        return true;
    }
};
}
