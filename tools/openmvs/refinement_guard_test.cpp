#include "../../android/app/src/main/cpp/refinement_bounds.h"
#include <cstdio>

int main() {
    structura::RefinementBounds bounds;
    // Actual pre-refinement bounds from the failing tt phone result.
    bounds.add(-.12804395f, -.22541825f, -.36481100f);
    bounds.add(.11964743f, .07371429f, -.06716722f);
    if (!bounds.containsRefined(.120f, .074f, -.067f)) return 1;
    if (bounds.containsRefined(.89513397f, .58063173f, .14401393f)) return 2;
    if (bounds.containsRefined(NAN, 0.f, -.2f)) return 3;
    if (bounds.containsRefined(0.f, -INFINITY, -.2f)) return 4;
    std::puts("Geometry guard passed: local corrections accepted; tt spike and nonfinite vertices rejected");
    return 0;
}
