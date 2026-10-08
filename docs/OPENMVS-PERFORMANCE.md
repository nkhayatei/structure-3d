# On-device OpenMVS performance

## Problem and measured baseline

The S24 Ultra CPU prototype is not suitable for routine mobile reconstruction
at its measured latency. The 68-photo `tt` baseline took 1,401.473 seconds
(23 minutes 21 seconds). Depth/fusion took 728.943 seconds, meshing 41.707,
refinement 410.658 and texture/export 200.180. Severe thermal status was observed.
The resulting model also failed the visual quality goal. A long computation is
not evidence of accurate geometry.

## Correction on 2026-10-07

The custom Android CMake build omitted both `_USE_OPENMP` and `-fopenmp`.
Consequently upstream OpenMVS loops guarded by OpenMP were compiled serially,
even though explicit depth/refinement workers used two threads. The build now
activates those existing parallel branches throughout Common/Math/IO/MVS and
statically links the NDK OpenMP runtime. This avoids a missing `libomp.so`
dependency in the APK.

The JNI adapter retains two explicit workers, sets a process-wide OpenMP thread
limit of two before runtime initialization, disables nested active teams, and
uses passive waiting with zero block time. Changing only `omp_set_num_threads`
would not constrain teams launched from unrelated native caller threads. Input
photo resolution, view consistency thresholds, mesh refinement and source
texture settings remain unchanged. Reports include `openMpEnabled` and
`openMpThreads`; Android logs record both the team setting and process limit.

### Verification

- Full native build: all 51 steps completed; the final adapter rebuild also
  linked successfully. A compile-time error prevents silently building the
  adapter without OpenMP.
- ELF dependencies do not include `libomp.so`; the runtime is linked statically.
- A small native test loaded the newly built library and matching OpenCV/C++
  dependencies on S24 Ultra in an independent temporary process, while the
  original application reconstruction remained running. It entered OpenMP from
  an external pthread and reported exactly two team threads, a process limit
  of two, and the correct reduction sum 49,995,000.
- Probe result: `build/openmvs-openmp-phone-probe.log`.
- Reusable probe source: `tools/openmvs/runtime_probe.c`.
- The instrumentation counterpart is `OpenMvsParallelRuntimeTest`; it has not
  yet run against an installed APK containing this change.
- Profile APK and Android instrumentation package builds passed. The APK embeds
  exactly the newly stripped 6,612,648-byte library; ELF load segments retain
  16 KB alignment. APK SHA-256:
  `897d99f706db223aa42d5d07555627e6b336cdd784e92678754654ca083d8a6e`.
- Installation and full comparative reconstruction are deferred while the
  user's active `tt` attempt (`openmvs-1791326619950`) continues. Its log advances
  through actual refinement iterations; the progress label is not evidence of
  a stalled loop. The current phone still runs the preceding non-OpenMP APK.

This verifies parallel execution, not a speed-up of the complete reconstruction.
An end-to-end comparison of the same photos, settings and sufficiently cooled
phone is still required. No reconstruction-time target or quality improvement
is claimed from this correction alone. Do not install over the user's running
reconstruction or start a competing full benchmark.
