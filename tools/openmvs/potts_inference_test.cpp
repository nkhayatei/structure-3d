// Exercise the actual patched upstream LBP against its retained generic path.
#include <algorithm>
#include <vector>
#include <limits>
#include <chrono>
#include <random>
#include <iostream>
#include <stdexcept>
#include <cmath>
#define MATH_API
#define STCALL
#define TD_TIMER_STARTD()
#define DEBUG_ULTIMATE(...)
namespace SEACAVE { using int_t = long long; }
#include "LBP.h"
using SEACAVE::LBPInference;
float potts(unsigned, unsigned, unsigned a, unsigned b) {
    return a == b && a != 0 ? 0.f : 1000.f;
}
void check(bool ok, const char* message) { if (!ok) throw std::runtime_error(message); }
void build(LBPInference& old, LBPInference& fast, unsigned count,
           unsigned labels, unsigned seed, bool decimal = false) {
    std::mt19937 random(seed);
    old.SetNumNodes(count); fast.SetNumNodes(count);
    old.SetSmoothCost(potts); fast.SetSmoothCostBoundedPotts(potts);
    for (unsigned n = 1; n < count; ++n) {
        old.SetNeighbors(n-1,n); fast.SetNeighbors(n-1,n);
        if (n > 3 && n%3 == 0) {old.SetNeighbors(n-3,n);fast.SetNeighbors(n-3,n);}
    }
    for (unsigned n=0; n<count; ++n) {
        // Unsorted, sparse and unequal candidate sets, with undefined label 0.
        old.SetDataCost(0,n,1000.f);fast.SetDataCost(0,n,1000.f);
        for(unsigned l=labels; l>0; --l) {
            if ((random()%5)==0) continue;
            float cost = float(random()%1000) / (decimal ? 7.f : 1.f);
            old.SetDataCost(l,n,cost);fast.SetDataCost(l,n,cost);
        }
    }
}
int main() {
    for(unsigned seed=0;seed<100;++seed) {
        LBPInference old,fast;
        build(old,fast,80,2+seed%60,seed);
        for(unsigned iter=0;iter<8;++iter) {
            old.Optimize(1);fast.Optimize(1);
            check(old.ComputeEnergy()==fast.ComputeEnergy(),"Integer Potts energy mismatch");
            for(unsigned n=0;n<80;++n)check(old.GetLabel(n)==fast.GetLabel(n),"Potts label mismatch");
        }
    }
    for(unsigned labels : {160u,161u,200u}) {
        LBPInference old,fast;build(old,fast,40,labels,42,true);
        old.Optimize(4);fast.Optimize(4);
        check(std::abs(old.ComputeEnergy()-fast.ComputeEnergy()) < .1f,"Floating/fallback energy mismatch");
        for(unsigned n=0;n<40;++n)check(old.GetLabel(n)==fast.GetLabel(n),"Floating/fallback label mismatch");
    }
    LBPInference old,fast;build(old,fast,4000,64,799);
    auto start=std::chrono::steady_clock::now();old.Optimize(3);
    auto middle=std::chrono::steady_clock::now();fast.Optimize(3);
    auto end=std::chrono::steady_clock::now();
    check(old.ComputeEnergy()==fast.ComputeEnergy(),"Benchmark energy mismatch");
    for(unsigned n=0;n<4000;++n)check(old.GetLabel(n)==fast.GetLabel(n),"Benchmark label mismatch");
    std::cout << "Actual upstream LBP equivalence passed: 100 graphs x 8 iterations, labels 0/160/161/200, float fallback\n"
              << "Host benchmark: generic " << std::chrono::duration<double>(middle-start).count()
              << " s, bounded Potts " << std::chrono::duration<double>(end-middle).count() << " s\n";
}
