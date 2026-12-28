// Freestanding host fixture. Compile the real functions against NDK headers, with
// deterministic substitutes for the kernel, directory and allocator boundaries.
#include <fcntl.h>
#include <sys/uio.h>
#include <unistd.h>

static long record_io(long, int, const struct iovec *, int, unsigned long, unsigned long);
static int record_lock(int, int, struct flock64 *);
#define syscall record_io
#define fcntl record_lock
#include "python_api23_compat.c"

#define CHECK(expr) do { if (!(expr)) return __LINE__; } while (0)

static int last_error;
int *__errno(void) { return &last_error; }
pid_t getpid(void) { return 12; }

static int calls, operation;
static unsigned long low, high;
static struct iovec buffers[2];

static long record_io(long nr, int fd, const struct iovec *iov, int count,
                      unsigned long first, unsigned long second) {
    ++calls;
    operation = nr;
    low = first;
    high = second;
    if (fd != 42 || iov != buffers || count != 2) return -2;
    if (nr == SYS_preadv) return 7;  // Short read.
    errno = ENOSPC;
    return -1;
}

static struct flock64 seen;
static int owner;

static int record_lock(int fd, int command, struct flock64 *lock) {
    ++calls;
    operation = command;
    seen = *lock;
    if (fd != 42) {
        errno = EBADF;
        return -1;
    }
    if (command == F_GETLK64) {
        lock->l_type = owner ? F_WRLCK : F_UNLCK;
        lock->l_pid = owner;
    }
    return 0;
}

#ifndef __LP64__
static struct rlimit64 requested;
static int reading, writing;

int prlimit64(pid_t pid, int resource, const struct rlimit64 *in, struct rlimit64 *out) {
    ++calls;
    reading = out != NULL;
    writing = in != NULL;
    if (in) requested = *in;
    if (out) *out = (struct rlimit64){0x100000023ULL, RLIM64_INFINITY};
    if (pid == 9 && resource == RLIMIT_NOFILE) return 0;
    errno = EPERM;
    return -1;
}
#endif

int strcmp(const char *a, const char *b) {
    while (*a && *a == *b) { ++a; ++b; }
    return *a - *b;
}

size_t strlcpy(char *dest, const char *src, size_t size) {
    size_t n = 0;
    while (src[n]) {
        if (n + 1 < size) dest[n] = src[n];
        ++n;
    }
    if (size) dest[n < size ? n : size - 1] = 0;
    return n;
}

static struct dirent fixtures[] = {
    {.d_name = "."}, {.d_name = ".."}, {.d_name = "lo"},
    {.d_name = "gone"}, {.d_name = "local0"},
};
static struct dirent *entries[5];
static int scan_error, lookup_error = ENODEV, no_memory, allocations;
static _Alignas(struct if_nameindex) unsigned char storage[256];

int scandir(const char *path, struct dirent ***result, int (*filter)(const struct dirent *),
            int (*sort)(const struct dirent **, const struct dirent **)) {
    if (scan_error || strcmp(path, "/sys/class/net") || sort) {
        errno = EACCES;
        return -1;
    }
    int count = 0;
    for (int i = 0; i < 5; ++i) {
        if (filter(&fixtures[i])) entries[count++] = &fixtures[i];
    }
    *result = entries;
    allocations += count + 1;
    return count;
}

unsigned if_nametoindex(const char *name) {
    if (!strcmp(name, "lo")) return 1;
    if (!strcmp(name, "local0")) return 99;
    errno = !strcmp(name, "gone") ? lookup_error : EINVAL;
    return 0;
}

void *calloc(size_t n, size_t size) {
    if (no_memory || n * size > sizeof(storage)) return NULL;
    for (size_t i = 0; i < n * size; ++i) storage[i] = 0;
    ++allocations;
    return storage;
}

void free(void *ptr) {
    if (ptr) --allocations;
    errno = EIO;  // A cleanup call must not mask the real failure.
}

int check_compat(void) {
    const off64_t large = 0x12345678fedcba98LL;
    CHECK(preadv(42, buffers, 2, large) == 7 && calls == 1 && operation == SYS_preadv);
#ifdef __LP64__
    CHECK(low == (unsigned long)large && high == 0);
#else
    CHECK(low == 0xfedcba98UL && high == 0x12345678UL);
#endif
    CHECK(pwritev(42, buffers, 2, -2) == -1 && errno == ENOSPC);
    CHECK(calls == 2 && operation == SYS_pwritev && low == (unsigned long)-2);
#ifdef __LP64__
    CHECK(high == 0);
#else
    CHECK(high == ~0UL);
#endif
    CHECK(lockf(42, F_LOCK, large) == 0 && operation == F_SETLKW64);
    CHECK(seen.l_whence == SEEK_CUR && seen.l_start == 0 && seen.l_len == large);
    CHECK(seen.l_type == F_WRLCK);
    CHECK(lockf(42, F_TLOCK, -5) == 0 && operation == F_SETLK64);
    CHECK(seen.l_type == F_WRLCK && seen.l_len == -5);
    CHECK(lockf(42, F_ULOCK, 0) == 0 && operation == F_SETLK64);
    CHECK(seen.l_type == F_UNLCK && seen.l_len == 0);
    CHECK(lockf(42, F_TEST, 0) == 0 && operation == F_GETLK64 && seen.l_type == F_RDLCK);
    owner = getpid();
    CHECK(lockf(42, F_TEST, 1) == 0);
    owner = 7;
    CHECK(lockf(42, F_TEST, 1) == -1 && errno == EACCES);
    CHECK(lockf(-1, F_TEST, 1) == -1 && errno == EBADF);
    CHECK(lockf(42, -1, 1) == -1 && errno == EINVAL && calls == 9);

#ifndef __LP64__
    struct rlimit limits = {100, RLIM_INFINITY};
    calls = 0;
    CHECK(prlimit(9, RLIMIT_NOFILE, &limits, &limits) == 0 && calls == 1);
    CHECK(reading && writing && requested.rlim_cur == 100 && requested.rlim_max == RLIM64_INFINITY);
    CHECK(limits.rlim_cur == 35 && limits.rlim_max == RLIM_INFINITY);
    CHECK(prlimit(9, RLIMIT_NOFILE, NULL, &limits) == 0 && reading && !writing);
    CHECK(prlimit(9, RLIMIT_NOFILE, &limits, NULL) == 0 && !reading && writing);
    limits.rlim_cur = 75;
    CHECK(prlimit(0, RLIMIT_NOFILE, NULL, &limits) == -1 && errno == EPERM);
    CHECK(limits.rlim_cur == 75 && calls == 4);
#endif

    struct if_nameindex *list = if_nameindex();
    CHECK(list && allocations == 1 && list[0].if_name != fixtures[2].d_name);
    CHECK(list[0].if_index == 1 && !strcmp(list[0].if_name, "lo"));
    CHECK(list[1].if_index == 99 && !strcmp(list[1].if_name, "local0"));
    CHECK(!list[2].if_index && !list[2].if_name);
    if_freenameindex(list);
    if_freenameindex(NULL);
    CHECK(!allocations);
    lookup_error = EPERM;
    CHECK(!if_nameindex() && errno == EPERM && !allocations);
    no_memory = 1;
    CHECK(!if_nameindex() && errno == ENOBUFS && !allocations);
    scan_error = 1;
    CHECK(!if_nameindex() && errno == EACCES && !allocations);
    return 0;
}
