// Missing bionic entry points used by the pinned CPython build on Android 6.
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <net/if.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <unistd.h>

// Only LP32 imports the explicitly large-file variants.
#ifndef __LP64__
#define lockf lockf64
#define preadv preadv64
#define pwritev pwritev64
#endif

int lockf(int fd, int op, off64_t length) {
    struct flock64 lock = {.l_type = F_WRLCK, .l_whence = SEEK_CUR, .l_len = length};
    switch (op) {
        case F_LOCK:
            return fcntl(fd, F_SETLKW64, &lock);
        case F_TLOCK:
            return fcntl(fd, F_SETLK64, &lock);
        case F_ULOCK:
            lock.l_type = F_UNLCK;
            return fcntl(fd, F_SETLK64, &lock);
        case F_TEST:
            // Android N tests for a conflicting writer and reports EACCES.
            lock.l_type = F_RDLCK;
            if (fcntl(fd, F_GETLK64, &lock) == -1) return -1;
            if (lock.l_type == F_UNLCK || lock.l_pid == getpid()) return 0;
            errno = EACCES;
            return -1;
        default:
            errno = EINVAL;
            return -1;
    }
}

// Linux takes two word-sized arguments here, not an aligned off64_t on ARM32.
// Keep one syscall per vector so short transfers and the file position are preserved.
static ssize_t vector_io(long nr, int fd, const struct iovec *iov, int count, off64_t offset) {
#ifdef __LP64__
    return syscall(nr, fd, iov, count, (unsigned long)offset, 0UL);
#else
    return syscall(nr, fd, iov, count, (unsigned long)offset, (unsigned long)((uint64_t)offset >> 32));
#endif
}

ssize_t preadv(int fd, const struct iovec *iov, int count, off64_t offset) {
    return vector_io(SYS_preadv, fd, iov, count, offset);
}

ssize_t pwritev(int fd, const struct iovec *iov, int count, off64_t offset) {
    return vector_io(SYS_pwritev, fd, iov, count, offset);
}

#ifndef __LP64__
static rlim64_t widen_limit(rlim_t value) {
    return value == RLIM_INFINITY ? RLIM64_INFINITY : value;
}

static rlim_t narrow_limit(rlim64_t value) {
    // Android N narrows finite values to rlim_t, including those above 4 GiB.
    return value == RLIM64_INFINITY ? RLIM_INFINITY : (rlim_t)value;
}

int prlimit(pid_t pid, int resource, const struct rlimit *requested, struct rlimit *previous) {
    struct rlimit64 in, out;
    if (requested) {
        in.rlim_cur = widen_limit(requested->rlim_cur);
        in.rlim_max = widen_limit(requested->rlim_max);
    }
    if (prlimit64(pid, resource, requested ? &in : NULL, previous ? &out : NULL) == -1) {
        return -1;
    }
    if (previous) {
        previous->rlim_cur = narrow_limit(out.rlim_cur);
        previous->rlim_max = narrow_limit(out.rlim_max);
    }
    return 0;
}
#endif

static int interface_entry(const struct dirent *entry) {
    return strcmp(entry->d_name, ".") && strcmp(entry->d_name, "..");
}

struct if_nameindex *if_nameindex(void) {
    // sysfs includes down and addressless interfaces. Only query local indexes.
    struct dirent **entries = NULL;
    int count = scandir("/sys/class/net", &entries, interface_entry, NULL);
    if (count < 0) return NULL;

    // One allocation for the terminated array and all its name strings.
    size_t slots = (size_t)count + 1;
    struct if_nameindex *list = calloc(slots, sizeof(*list) + IF_NAMESIZE);
    int error = list ? 0 : ENOBUFS;
    int used = 0;
    for (int i = 0; i < count && !error; ++i) {
        const char *name = entries[i]->d_name;
        unsigned index = if_nametoindex(name);
        if (!index) {
            // An interface can disappear between scandir and the index lookup.
            if (errno != ENODEV && errno != ENXIO) error = errno;
            continue;
        }
        char *copy = (char *)(list + slots) + (size_t)used * IF_NAMESIZE;
        if (strlcpy(copy, name, IF_NAMESIZE) >= IF_NAMESIZE) {
            error = ENAMETOOLONG;
            break;
        }
        list[used++] = (struct if_nameindex){.if_index = index, .if_name = copy};
    }
    for (int i = 0; i < count; ++i) free(entries[i]);
    free(entries);
    if (error) {
        free(list);
        errno = error;
        return NULL;
    }
    return list;
}

void if_freenameindex(struct if_nameindex *list) {
    free(list);
}
