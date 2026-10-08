/* Verify the new library on Android without replacing the running application.
 * This is a bounded runtime check, not a reconstruction performance benchmark. */
#include <dlfcn.h>
#include <pthread.h>
#include <stdio.h>

static void (*probe)(int*);
static int values[3];
static void* from_external_thread(void* unused) {
    (void)unused;
    probe(values);
    return NULL;
}
int main(int argc, char** argv) {
    if (argc != 2) return 2;
    void* library = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (!library) { fprintf(stderr, "%s\n", dlerror()); return 3; }
    probe = (void (*)(int*))dlsym(library, "structura_openmp_runtime_info");
    if (!probe) { fprintf(stderr, "%s\n", dlerror()); return 4; }
    pthread_t thread;
    if (pthread_create(&thread, NULL, from_external_thread, NULL)) return 5;
    pthread_join(thread, NULL);
    printf("{\"teamThreads\":%d,\"processThreadLimit\":%d,\"sum\":%d}\n",
           values[0], values[1], values[2]);
    /* The sum detects lost/duplicated reduction work in the parallel loop. */
    return values[0] == 2 && values[1] == 2 && values[2] == 49995000 ? 0 : 6;
}
