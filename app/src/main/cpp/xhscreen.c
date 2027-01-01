// SPDX-License-Identifier: MIT
// libxhscreen.so: shows xnuhost's frames (display.sock, runtime/display/src/xhd.h) in a Surface.
// Adapted from runtime/display/src/jni.c's nRun, for the Java class com.asoft.ios.HostedScreen.
// Everything that comes over the socket is untrusted: xhd.c checks the hello; the copy is clipped to both
// the mapped frame and the locked buffer.
#define _GNU_SOURCE
#include "xhd.h"
#include "goggles.h"
#include "hwbuf.h"
#include <android/hardware_buffer.h>
#include <android/looper.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <android/surface_control.h>
#include <dlfcn.h>
#include <errno.h>
#include <jni.h>
#include <linux/sync_file.h>
#include <poll.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/eventfd.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

#define TAG "hosted"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

#define FORMAT_RGBA_8888 1
#define FORMAT_RGBX_8888 2
#define FORMAT_BGRA_8888 5              // HAL_PIXEL_FORMAT_BGRA_8888: the guest's bytes as they are; not for surfaceflinger (xhd.h, #979)
#define HELLO_WAIT_MS 3000
#define STAT_NS 5000000000ull

struct context {
  int fd, evfd;
  volatile int stop;
  struct xhd_frame frame;
  // The layer of the own-buffers path and the view's size it is fitted into; the UI thread changes the size while
  // the display thread runs, so both are under layer_lock.
  pthread_mutex_t layer_lock;
  ASurfaceControl *layer;
  uint32_t view_w, view_h;
  int turn;                                        // quarter turns clockwise the frame is shown at (0: as it is)
  bool goggles;                                    // the layer shows the goggles' picture, as large as the view; under layer_lock too
  bool translucent;                                // the frame's fourth byte is its opacity (nSetTranslucent), and something is shown behind
  uint64_t frames, lock_ns, copy_ns, pixels;       // totals, read by nStats from another thread (atomics)
};

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static struct context *g_opening;                  // the context nOpen is waiting in, so nStop(0) can end that wait

static uint64_t now_ns(void)
{
  struct timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return (uint64_t)t.tv_sec * 1000000000ull + (uint64_t)t.tv_nsec;
}

static void request_stop(struct context *c)
{
  c->stop = 1;
  uint64_t one = 1;
  if (write(c->evfd, &one, sizeof one) < 0) { }
}

JNIEXPORT jlong JNICALL Java_com_asoft_ios_HostedScreen_nOpen(JNIEnv *env, jclass type, jstring socket_path, jint wait_ms)
{
  (void)type;
  const char *path = (*env)->GetStringUTFChars(env, socket_path, NULL);
  if (!path) return 0;
  struct context *c = calloc(1, sizeof *c);
  if (!c) { (*env)->ReleaseStringUTFChars(env, socket_path, path); return 0; }
  c->fd = -1;
  c->frame.memfd = -1;
  pthread_mutex_init(&c->layer_lock, NULL);
  c->evfd = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
  if (c->evfd < 0) {
    LOGE("screen: eventfd: %s", strerror(errno));
    (*env)->ReleaseStringUTFChars(env, socket_path, path);
    pthread_mutex_destroy(&c->layer_lock);
    free(c);
    return 0;
  }
  pthread_mutex_lock(&g_lock);
  g_opening = c;
  pthread_mutex_unlock(&g_lock);

  int error = 0;
  int fd = xhd_connect(path, wait_ms, &c->stop);
  if (fd < 0) {
    error = -fd;
    if (!c->stop && error != ENOENT && error != ECONNREFUSED) LOGE("screen: %s: connect: %s", path, strerror(error));
  } else {
    c->fd = fd;
    struct pollfd p[2] = { { fd, POLLIN, 0 }, { c->evfd, POLLIN, 0 } };
    int ready;
    do ready = poll(p, 2, HELLO_WAIT_MS); while (ready < 0 && errno == EINTR);
    if (ready < 0) error = errno;
    else if (!ready) error = ETIMEDOUT;
    else if (c->stop || (p[1].revents & POLLIN)) error = ECANCELED;
    else error = -xhd_recv_hello(fd, &c->frame, 0);
    if (error && error != ECANCELED) LOGE("screen: %s: no usable hello: %s", path, strerror(error));
  }
  (*env)->ReleaseStringUTFChars(env, socket_path, path);
  pthread_mutex_lock(&g_lock);
  g_opening = NULL;
  pthread_mutex_unlock(&g_lock);
  if (error || fd < 0) {
    if (c->fd >= 0) close(c->fd);
    close(c->evfd);
    pthread_mutex_destroy(&c->layer_lock);
    free(c);
    return 0;
  }
  return (jlong)(intptr_t)c;
}

JNIEXPORT jintArray JNICALL Java_com_asoft_ios_HostedScreen_nInfo(JNIEnv *env, jclass type, jlong handle)
{
  (void)type;
  struct context *c = (struct context *)(intptr_t)handle;
  jint values[4] = { 0, 0, 0, 0 };
  if (c) { values[0] = (jint)c->frame.width; values[1] = (jint)c->frame.height; values[2] = (jint)c->frame.stride; values[3] = (jint)c->frame.format; }
  jintArray array = (*env)->NewIntArray(env, 4);
  if (array) (*env)->SetIntArrayRegion(env, array, 0, 4, values);
  return array;
}

JNIEXPORT jlongArray JNICALL Java_com_asoft_ios_HostedScreen_nStats(JNIEnv *env, jclass type, jlong handle)
{
  (void)type;
  struct context *c = (struct context *)(intptr_t)handle;
  jlong values[4] = { 0, 0, 0, 0 };
  if (c) {
    values[0] = (jlong)__atomic_load_n(&c->frames, __ATOMIC_RELAXED);
    values[1] = (jlong)__atomic_load_n(&c->lock_ns, __ATOMIC_RELAXED);
    values[2] = (jlong)__atomic_load_n(&c->copy_ns, __ATOMIC_RELAXED);
    values[3] = (jlong)__atomic_load_n(&c->pixels, __ATOMIC_RELAXED);
  }
  jlongArray array = (*env)->NewLongArray(env, 4);
  if (array) (*env)->SetLongArrayRegion(env, array, 0, 4, values);
  return array;
}

// handle 0: ends the wait of the nOpen that is running now, if any.
JNIEXPORT void JNICALL Java_com_asoft_ios_HostedScreen_nStop(JNIEnv *env, jclass type, jlong handle)
{
  (void)env; (void)type;
  if (handle) { request_stop((struct context *)(intptr_t)handle); return; }
  pthread_mutex_lock(&g_lock);
  if (g_opening) request_stop(g_opening);
  pthread_mutex_unlock(&g_lock);
}

JNIEXPORT void JNICALL Java_com_asoft_ios_HostedScreen_nClose(JNIEnv *env, jclass type, jlong handle)
{
  (void)env; (void)type;
  struct context *c = (struct context *)(intptr_t)handle;
  if (!c) return;
  if (c->fd >= 0) close(c->fd);
  if (c->evfd >= 0) close(c->evfd);
  xhd_frame_close(&c->frame);
  pthread_mutex_destroy(&c->layer_lock);
  free(c);
}

// Posts frames until the socket closes (0) or nStop (1); negative on an error.
// Quarter turns clockwise as Android's buffer transform.
static int32_t turn_transform(int turn)
{
  return turn == 1 ? ANATIVEWINDOW_TRANSFORM_ROTATE_90 : turn == 2 ? ANATIVEWINDOW_TRANSFORM_ROTATE_180
       : turn == 3 ? ANATIVEWINDOW_TRANSFORM_ROTATE_270 : ANATIVEWINDOW_TRANSFORM_IDENTITY;
}

// Pacing as in the reference: ANativeWindow_lock blocks until the next buffer is free, every flush that
// came meanwhile is one post.
JNIEXPORT jint JNICALL Java_com_asoft_ios_HostedScreen_nRun(JNIEnv *env, jclass type, jlong handle, jobject surface)
{
  (void)type;
  struct context *c = (struct context *)(intptr_t)handle;
  if (!c) return -1;
  const struct xhd_frame *f = &c->frame;
  ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
  if (!window) { LOGE("screen: no native window for the surface"); return -1; }
  // R,G,B,X with B and R swapped in the copy: a B,G,R,A buffer aborts Android 16's GLES surfaceflinger ("Unable to generate
  // SkImage") when it composes the layer on the GPU (xhd.h; #979, and #820 on the S22/S23). B,G,R,A only where no R,G,B,X
  // buffer can be had.
  int format = FORMAT_RGBX_8888;
  ANativeWindow_setBuffersGeometry(window, (int32_t)f->width, (int32_t)f->height, format);
  pthread_mutex_lock(&c->layer_lock);
  int turn = c->turn;
  pthread_mutex_unlock(&c->layer_lock);
  if (turn) ANativeWindow_setBuffersTransform(window, turn_transform(turn));
  struct xhd_rect pending = { 0, 0, f->width, f->height };
  unsigned long frames = 0;
  int result = 0;
  // statistics of the current 5 s window
  uint64_t since = 0, w_frames = 0, w_lock = 0, w_lock_max = 0, w_copy = 0, w_copy_max = 0, w_pixels = 0;
  for (;;) {
    struct pollfd fds[2] = { { c->fd, POLLIN, 0 }, { c->evfd, POLLIN, 0 } };
    int ready = poll(fds, 2, pending.w ? 0 : -1);
    if (ready < 0 && errno != EINTR) { result = -3; break; }
    if (c->stop || (ready > 0 && (fds[1].revents & POLLIN))) { result = 1; break; }
    if (xhd_drain(c->fd, f, &pending) < 0) { result = 0; break; }
    if (!pending.w) continue;
    // The first posts fill whole buffers; after that the window copies back what the last frame had and
    // hands out the rectangle that has to be drawn (it may be larger than what was asked).
    ARect dirty = { (int32_t)pending.x, (int32_t)pending.y, (int32_t)(pending.x + pending.w), (int32_t)(pending.y + pending.h) };
    if (frames < 4) dirty = (ARect){ 0, 0, (int32_t)f->width, (int32_t)f->height };
    ANativeWindow_Buffer buffer;
    uint64_t t0 = now_ns();
    int error = ANativeWindow_lock(window, &buffer, &dirty);
    uint64_t t1 = now_ns();
    if (error) {
      if (frames == 0 && format != FORMAT_BGRA_8888) {        // no R,G,B,X buffers here: B,G,R,A, the bytes as they are
        LOGI("screen: no buffer in format %d (%d), using B,G,R,A", format, error);
        format = FORMAT_BGRA_8888;
        ANativeWindow_setBuffersGeometry(window, (int32_t)f->width, (int32_t)f->height, format);
        continue;
      }
      LOGE("screen: the surface's buffer could not be locked (%d)", error);
      result = -2;
      break;
    }
    if (buffer.format != FORMAT_BGRA_8888 && buffer.format != FORMAT_RGBX_8888 && buffer.format != FORMAT_RGBA_8888) {
      LOGE("screen: unusable buffer format %d", buffer.format);
      ANativeWindow_unlockAndPost(window);
      result = -4;
      break;
    }
    struct xhd_rect r = { 0, 0, 0, 0 };
    if (dirty.left < 0) dirty.left = 0;
    if (dirty.top < 0) dirty.top = 0;
    if (dirty.right > dirty.left && dirty.bottom > dirty.top) {
      r = (struct xhd_rect){ (uint32_t)dirty.left, (uint32_t)dirty.top, (uint32_t)(dirty.right - dirty.left), (uint32_t)(dirty.bottom - dirty.top) };
      uint32_t width = buffer.width > 0 && (uint32_t)buffer.width < f->width ? (uint32_t)buffer.width : f->width;
      uint32_t height = buffer.height > 0 && (uint32_t)buffer.height < f->height ? (uint32_t)buffer.height : f->height;
      if (buffer.width > 0 && buffer.height > 0 && buffer.stride >= buffer.width && buffer.bits && xhd_rect_clip(&r, width, height))
        xhd_copy(buffer.bits, (size_t)buffer.stride * 4, f->pixels, f->stride, r, buffer.format != FORMAT_BGRA_8888);
      else
        r.w = r.h = 0;
    }
    uint64_t t2 = now_ns();
    ANativeWindow_unlockAndPost(window);
    if (frames++ == 0)
      LOGI("screen: connected %ux%u stride %u; window buffers %dx%d stride %d format %d", f->width, f->height, f->stride,
           buffer.width, buffer.height, buffer.stride, buffer.format);
    pending = (struct xhd_rect){ 0, 0, 0, 0 };

    uint64_t lock_ns = t1 - t0, copy_ns = t2 - t1, pixels = (uint64_t)r.w * r.h;
    __atomic_add_fetch(&c->frames, 1, __ATOMIC_RELAXED);
    __atomic_add_fetch(&c->lock_ns, lock_ns, __ATOMIC_RELAXED);
    __atomic_add_fetch(&c->copy_ns, copy_ns, __ATOMIC_RELAXED);
    __atomic_add_fetch(&c->pixels, pixels, __ATOMIC_RELAXED);
    if (!since) since = t0;
    w_frames++; w_lock += lock_ns; w_copy += copy_ns; w_pixels += pixels;
    if (lock_ns > w_lock_max) w_lock_max = lock_ns;
    if (copy_ns > w_copy_max) w_copy_max = copy_ns;
    uint64_t now = now_ns();
    if (now - since >= STAT_NS) {
      double secs = (double)(now - since) / 1e9;
      double area = 100.0 * (double)w_pixels / ((double)w_frames * f->width * f->height);
      LOGI("screen: %llu frames posted in %.1f s; lock wait mean %llu us max %llu us; copy mean %llu us max %llu us; mean area %.1f %% of the frame",
           (unsigned long long)w_frames, secs, (unsigned long long)(w_lock / w_frames / 1000), (unsigned long long)(w_lock_max / 1000),
           (unsigned long long)(w_copy / w_frames / 1000), (unsigned long long)(w_copy_max / 1000), area);
      since = now;
      w_frames = w_lock = w_lock_max = w_copy = w_copy_max = w_pixels = 0;
    }
  }
  // The window's own size again, unturned: the size and the turn stay with the window, and the next black frame under the
  // own buffers' layer would scale that layer with it (a Duo folded quickly showed its picture at half size in a corner).
  ANativeWindow_setBuffersGeometry(window, 0, 0, 0);
  if (turn) ANativeWindow_setBuffersTransform(window, turn_transform(0));
  ANativeWindow_release(window);
  LOGI("screen: %s after %lu frames", result == 0 ? "the socket closed" : result == 1 ? "asked to stop" : "error", frames);
  return result;
}

// ---- the helper's own buffers ----------------------------------------------------------------------------------------
// Instead of copying the memfd's frame into the window's buffer queue, the app allocates RING_BUFFERS Android buffers and
// hands xnuhost their dma-bufs (xhd.h: buffer, ready). xnuhost writes each frame straight into a free one and names it
// (show); the app presents that buffer on a layer and gives it back once surfaceflinger lets go of it (release, with the
// fence). The frame is copied once, by xnuhost, and the display thread never touches the pixels.
//
// The layer is a child of the SurfaceView's own layer (ASurfaceControl_createFromWindow on the view's Surface; when that
// fails and the Java side passed the view's SurfaceControl, ASurfaceControl_fromJava + ASurfaceControl_create). A child
// stays inside the view's layer, which lies behind the window with a hole punched into it: the cover View above it keeps
// covering the picture and touch input keeps going to the SurfaceView. The parent itself holds a black frame (HostedScreen.java),
// which shows in the bars when the frame's aspect is not the view's.
// Looked up at run time: AHardwareBuffer_getNativeHandle (hwbuf.c), ASurfaceControl_fromJava (Android 14) and ASurfaceTransaction_setBufferWithRelease (Android 16;
// else setBuffer + setOnComplete + the previous release fence).
#define RING_BUFFERS 4
#define RING_UNSUPPORTED (-100)            // nRunRing: no ring here; the caller runs the copying loop
#define RING_ANSWER_MS 3000

typedef ASurfaceControl *(*ring_from_java_fn)(JNIEnv *, jobject);
typedef void (*ring_release_fn)(void *, int);
typedef void (*ring_set_release_fn)(ASurfaceTransaction *, ASurfaceControl *, AHardwareBuffer *, int, void *, ring_release_fn);

// State the transaction callbacks (binder threads) share with the display thread. One ring runs at a time; a late
// callback of an earlier connection carries an older generation and is dropped.
static struct {
  pthread_mutex_t lock;
  int fd;                                  // xnuhost's socket while the ring runs, else -1
  uint32_t gen;
  ASurfaceControl *layer;
  uint64_t shown, back;
  // the fallback without setBufferWithRelease: which buffers are with surfaceflinger, and which one is on screen
  bool held[RING_BUFFERS];
  uint32_t held_seq[RING_BUFFERS];
  int current;
  // for the home card's small picture (nSnapshot): read-only maps of the buffers' dma-bufs (NULL where the map failed),
  // their layout, and the buffer shown last (-1 before the first frame)
  const uint8_t *map[RING_BUFFERS];
  size_t map_bytes;
  uint32_t map_stride, map_width, map_height;
  int last;
} g_ring = { .lock = PTHREAD_MUTEX_INITIALIZER, .fd = -1, .current = -1, .last = -1 };

// out_w x out_h pixels of a B,G,R,X picture (R,G,B,X when rgbx), nearest neighbour, as opaque ARGB ints.
static void snapshot_rows(JNIEnv *env, jintArray out, jint out_w, jint out_h, jint *row, const uint8_t *pixels, uint32_t stride,
                          uint32_t width, uint32_t height, bool rgbx)
{
  const unsigned r = rgbx ? 0 : 2, b = rgbx ? 2 : 0;
  for (jint y = 0; y < out_h; y++) {
    const uint8_t *line = pixels + (size_t)((uint64_t)y * height / (uint32_t)out_h) * stride;
    for (jint x = 0; x < out_w; x++) {
      const uint8_t *p = line + (size_t)((uint64_t)x * width / (uint32_t)out_w) * 4;
      row[x] = (jint)(0xff000000u | (uint32_t)p[r] << 16 | (uint32_t)p[1] << 8 | (uint32_t)p[b]);
    }
    (*env)->SetIntArrayRegion(env, out, y * out_w, out_w, row);
  }
}

// A small copy of the frame for the home card's picture (HostedThumb): 0 when it was written, -1 without a picture that can
// be read. While the frames go through the app's own buffers the memfd's frame is not written (it stays black), so the
// picture is the buffer shown last, through its read-only map; on the copy path it is the memfd's frame. xnuhost may write
// under the read, and a torn small picture is fine. The Java side calls it with the connection's lock held, so the context
// is not closed under it; the ring's maps are read under the ring's lock, which its end takes before it unmaps them.
JNIEXPORT jint JNICALL Java_com_asoft_ios_HostedScreen_nSnapshot(JNIEnv *env, jclass type, jlong handle, jintArray out, jint out_w, jint out_h)
{
  (void)type;
  struct context *c = (struct context *)(intptr_t)handle;
  if (!c || !out || out_w <= 0 || out_h <= 0 || out_w > 4096 || out_h > 4096) return -1;
  if ((*env)->GetArrayLength(env, out) < out_w * out_h) return -1;
  jint *row = malloc((size_t)out_w * sizeof(jint));
  if (!row) return -1;
  int result = -1;
  bool ring = false;
  pthread_mutex_lock(&g_ring.lock);
  if (g_ring.fd >= 0 && g_ring.fd == c->fd) {
    ring = true;
    const uint8_t *pixels = g_ring.last >= 0 && g_ring.last < RING_BUFFERS ? g_ring.map[g_ring.last] : NULL;
    if (pixels && g_ring.map_width && g_ring.map_height && (size_t)g_ring.map_width * 4 <= g_ring.map_stride &&
        (size_t)g_ring.map_stride * g_ring.map_height <= g_ring.map_bytes) {
      snapshot_rows(env, out, out_w, out_h, row, pixels, g_ring.map_stride, g_ring.map_width, g_ring.map_height, true);
      result = 0;
    }
  }
  pthread_mutex_unlock(&g_ring.lock);
  const struct xhd_frame *f = &c->frame;
  if (!ring && f->pixels && f->width && f->height && (size_t)f->width * 4 <= f->stride && (size_t)f->stride * f->height <= f->bytes) {
    snapshot_rows(env, out, out_w, out_h, row, f->pixels, f->stride, f->width, f->height, false);
    result = 0;
  }
  free(row);
  return result;
}

static uintptr_t ring_context(unsigned index, uint32_t gen, uint32_t seq)
{
  return (uintptr_t)index | (uintptr_t)(gen & 0xffff) << 8 | (uintptr_t)seq << 24;
}

// With g_ring.lock held. The release message of buffer index; fence < 0: none (the buffer is free already).
static void ring_send_release(unsigned index, uint32_t seq, int fence)
{
  struct xhd_message m = { { 'X', 'H', 'D', 'R' }, index, seq, fence >= 0, 0 };
  char control[CMSG_SPACE(sizeof(int))];
  struct iovec iov = { &m, sizeof m };
  struct msghdr msg = { .msg_iov = &iov, .msg_iovlen = 1 };
  if (fence >= 0) {
    memset(control, 0, sizeof control);
    msg.msg_control = control;
    msg.msg_controllen = sizeof control;
    struct cmsghdr *cm = CMSG_FIRSTHDR(&msg);
    cm->cmsg_level = SOL_SOCKET;
    cm->cmsg_type = SCM_RIGHTS;
    cm->cmsg_len = CMSG_LEN(sizeof(int));
    memcpy(CMSG_DATA(cm), &fence, sizeof(int));
  }
  // never blocks: a callback runs on a binder thread, and xnuhost writes into the buffer again only after this
  ssize_t n;
  do n = sendmsg(g_ring.fd, &msg, MSG_NOSIGNAL | MSG_DONTWAIT); while (n < 0 && errno == EINTR);
  if (n < 0) LOGE("screen: ring: release of buffer %u not sent: %s", index, strerror(errno));
  else g_ring.back++;
}

// setBufferWithRelease: surfaceflinger lets go of one buffer; the callback owns the fence.
static void ring_on_release(void *context, int fence)
{
  uintptr_t v = (uintptr_t)context;
  unsigned index = (unsigned)(v & 0xff);
  uint32_t gen = (uint32_t)(v >> 8 & 0xffff), seq = (uint32_t)(v >> 24);
  pthread_mutex_lock(&g_ring.lock);
  if (g_ring.fd >= 0 && gen == (g_ring.gen & 0xffff) && index < RING_BUFFERS) ring_send_release(index, seq, fence);
  pthread_mutex_unlock(&g_ring.lock);
  if (fence >= 0) close(fence);
}

// ---- present reports for xnuhost's vsync lock (asoft-vsync-lock; XHDW with flags 1) ----------------------------------------
// xnuhost puts the guest's display tick on the panel's vsync grid. Choreographer's times (XHDV, below) are *expected* present
// times; to place its frames before surfaceflinger's latch it also needs when they were really presented and how long before that
// surfaceflinger latched them. Each transaction's completion (setOnComplete, a binder thread) gives the latch time and the present
// fence of the frame that showed it; the fence signals at the real present, later, so the completion only queues it and the pacing
// thread reads the fence's signal time when it has signalled and sends
//   { "XHDT", sequence, low, high of the present time (CLOCK_MONOTONIC ns; 0: not latched), ns from the latch to it (0xffffffff: not known) }.
// Only while xnuhost asks for them; an older xnuhost never does.
#define PRESENT_QUEUE 32
static struct {
  pthread_mutex_t lock;
  volatile int on;                          // XHDW's flags 1, for this ring
  unsigned n;
  struct { uint32_t gen, seq; int64_t latch; int fence; uint64_t queued; } q[PRESENT_QUEUE];
  unsigned long sent, unlatched, dropped;
} g_present = { .lock = PTHREAD_MUTEX_INITIALIZER };

// A transaction's completion: its latch time and the present fence, queued (the fence is ours to close).
static void present_take(void *context, ASurfaceTransactionStats *stats)
{
  if (!g_present.on) return;
  uintptr_t v = (uintptr_t)context;
  const uint32_t gen = (uint32_t)(v >> 8 & 0xffff), seq = (uint32_t)(v >> 24);
  const int64_t latch = ASurfaceTransactionStats_getLatchTime(stats);
  const int fence = ASurfaceTransactionStats_getPresentFenceFd(stats);
  pthread_mutex_lock(&g_present.lock);
  if (g_present.n < PRESENT_QUEUE) {
    g_present.q[g_present.n].gen = gen;
    g_present.q[g_present.n].seq = seq;
    g_present.q[g_present.n].latch = latch;
    g_present.q[g_present.n].fence = fence;
    g_present.q[g_present.n].queued = now_ns();
    g_present.n++;
  } else {
    g_present.dropped++;
    if (fence >= 0) close(fence);
  }
  pthread_mutex_unlock(&g_present.lock);
}

static void ring_on_present(void *context, ASurfaceTransactionStats *stats) { present_take(context, stats); }

// 1 with the fence's signal time (the latest of its fences), 0 while it has not signalled, -1 when it cannot be read.
static int present_fence_time(int fd, int64_t *at)
{
  struct sync_file_info info;
  memset(&info, 0, sizeof info);
  if (ioctl(fd, SYNC_IOC_FILE_INFO, &info) < 0) return -1;
  if (info.status == 0) return 0;
  if (info.status < 0 || !info.num_fences || info.num_fences > 16) return -1;
  struct sync_fence_info fences[16];
  memset(fences, 0, sizeof fences);
  const uint32_t n = info.num_fences;
  memset(&info, 0, sizeof info);
  info.num_fences = n;
  info.sync_fence_info = (uint64_t)(uintptr_t)fences;
  if (ioctl(fd, SYNC_IOC_FILE_INFO, &info) < 0 || info.status != 1) return info.status == 0 ? 0 : -1;
  uint64_t latest = 0;
  for (uint32_t i = 0; i < n && i < 16; i++) if (fences[i].timestamp_ns > latest) latest = fences[i].timestamp_ns;
  if (!latest) return -1;
  *at = (int64_t)latest;
  return 1;
}

// The pacing thread: the queued presents whose fences have signalled go to xnuhost; one not signalled after a second is dropped.
static void present_poll(void)
{
  pthread_mutex_lock(&g_present.lock);
  unsigned keep = 0;
  for (unsigned i = 0; i < g_present.n; i++) {
    int64_t present = 0;
    int got = 0;
    const int64_t latch = g_present.q[i].latch;
    if (latch > 0 && g_present.q[i].fence >= 0) got = present_fence_time(g_present.q[i].fence, &present);
    else if (latch <= 0) got = 1;                                 // not latched: replaced before surfaceflinger took it
    else got = -1;                                                // no present fence on this device: nothing to say
    if (got == 0 && now_ns() - g_present.q[i].queued < 1000000000ull) { g_present.q[keep++] = g_present.q[i]; continue; }
    if (got == 1) {
      const uint32_t before = latch > 0 && present > latch && present - latch < 1000000000ll ? (uint32_t)(present - latch) : 0xffffffffu;
      struct xhd_message m = { { 'X', 'H', 'D', 'T' }, g_present.q[i].seq, (uint32_t)(uint64_t)present, (uint32_t)((uint64_t)present >> 32), before };
      pthread_mutex_lock(&g_ring.lock);
      if (g_ring.fd >= 0 && (g_ring.gen & 0xffff) == g_present.q[i].gen &&
          send(g_ring.fd, &m, sizeof m, MSG_NOSIGNAL | MSG_DONTWAIT) == (ssize_t)sizeof m) {
        if (present) g_present.sent++; else g_present.unlatched++;
      }
      pthread_mutex_unlock(&g_ring.lock);
    } else g_present.dropped++;
    if (g_present.q[i].fence >= 0) close(g_present.q[i].fence);
  }
  g_present.n = keep;
  pthread_mutex_unlock(&g_present.lock);
}

// The ring's end: no more reports, the queued fences closed.
static void present_end(void)
{
  g_present.on = 0;
  pthread_mutex_lock(&g_present.lock);
  for (unsigned i = 0; i < g_present.n; i++) if (g_present.q[i].fence >= 0) close(g_present.q[i].fence);
  g_present.n = 0;
  pthread_mutex_unlock(&g_present.lock);
}

// setOnComplete: the transaction with buffer index and sequence seq was presented, so every buffer shown before it is
// no longer read. The one that was on screen until now gets the previous release fence; one that was replaced before it
// reached the screen was never read and is free at once.
static void ring_on_complete(void *context, ASurfaceTransactionStats *stats)
{
  uintptr_t v = (uintptr_t)context;
  unsigned index = (unsigned)(v & 0xff);
  uint32_t gen = (uint32_t)(v >> 8 & 0xffff), seq = (uint32_t)(v >> 24);
  pthread_mutex_lock(&g_ring.lock);
  if (g_ring.fd >= 0 && gen == (g_ring.gen & 0xffff) && index < RING_BUFFERS) {
    for (unsigned i = 0; i < RING_BUFFERS; i++) {
      if (!g_ring.held[i] || i == index || (int32_t)(g_ring.held_seq[i] - seq) >= 0) continue;
      int fence = -1;
      if ((int)i == g_ring.current && g_ring.layer) fence = ASurfaceTransactionStats_getPreviousReleaseFenceFd(stats, g_ring.layer);
      ring_send_release(i, g_ring.held_seq[i], fence);
      if (fence >= 0) close(fence);
      g_ring.held[i] = false;
    }
    g_ring.current = (int)index;
  }
  pthread_mutex_unlock(&g_ring.lock);
  present_take(context, stats);
}

// The layer off the view and our reference dropped. ASurfaceControl_release alone keeps a layer that has a buffer on screen
// while its parent is (the NDK's rule), so a stale frame would sit above the copy path's picture or a newer layer.
static void ring_drop_layer(ASurfaceControl *layer)
{
  ASurfaceTransaction *t = ASurfaceTransaction_create();
  if (t) {
    ASurfaceTransaction_reparent(t, layer, NULL);
    ASurfaceTransaction_apply(t);
    ASurfaceTransaction_delete(t);
  }
  ASurfaceControl_release(layer);
}

static int ring_unsupported(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
static int ring_unsupported(const char *fmt, ...)
{
  char why[200];
  va_list ap;
  va_start(ap, fmt);
  vsnprintf(why, sizeof why, fmt, ap);
  va_end(ap);
  LOGI("screen: display path: copy from the memfd (%s)", why);
  return RING_UNSUPPORTED;
}

// With c->layer_lock held and c->layer set: the frame, scaled to the largest size that fits the view and centred.
static void ring_geometry(struct context *c, ASurfaceTransaction *t)
{
  struct xhd_fit fit;
  bool across = c->turn & 1;                       // a quarter turn: the frame's height is what is seen across
  xhd_fit(across ? c->frame.height : c->frame.width, across ? c->frame.width : c->frame.height, c->view_w, c->view_h, &fit);
  ARect source = { 0, 0, (int32_t)c->frame.width, (int32_t)c->frame.height };
  ARect dest = { (int32_t)fit.x, (int32_t)fit.y, (int32_t)(fit.x + fit.w), (int32_t)(fit.y + fit.h) };
  ASurfaceTransaction_setGeometry(t, c->layer, &source, &dest, turn_transform(c->turn));
}

static void ring_place(struct context *c)
{
  if (!c->view_w || !c->view_h) return;
  ASurfaceTransaction *t = ASurfaceTransaction_create();
  if (!t) return;
  if (!c->goggles) ring_geometry(c, t);            // the goggles' geometry goes with their picture
  ASurfaceTransaction_setVisibility(t, c->layer, ASURFACE_TRANSACTION_VISIBILITY_SHOW);
  // the X byte is not alpha, unless the guest was told to keep it one
  ASurfaceTransaction_setBufferTransparency(t, c->layer, c->translucent ? ASURFACE_TRANSACTION_TRANSPARENCY_TRANSLUCENT
                                                                          : ASURFACE_TRANSACTION_TRANSPARENCY_OPAQUE);
  ASurfaceTransaction_apply(t);
  ASurfaceTransaction_delete(t);
}

// visionOS with the phone's camera behind it: the guest's frame carries its alpha (colour premultiplied). Before nRunRing; the copy path
// (nRun) stays opaque.
JNIEXPORT void JNICALL Java_com_asoft_ios_HostedScreen_nSetTranslucent(JNIEnv *env, jclass type, jlong handle)
{
  (void)env; (void)type;
  struct context *c = (struct context *)(intptr_t)handle;
  if (!c) return;
  pthread_mutex_lock(&c->layer_lock);
  c->translucent = true;
  if (c->layer) ring_place(c);
  pthread_mutex_unlock(&c->layer_lock);
}

// With g_ring.lock held: how much of the frame shown last is opaque, clear and between, at 48 x 27 points. xnuhost may be writing into it.
static bool ring_alpha_count(unsigned *opaque, unsigned *clear, unsigned *between)
{
  const uint8_t *pixels = g_ring.last >= 0 && g_ring.last < RING_BUFFERS ? g_ring.map[g_ring.last] : NULL;
  if (!pixels || !g_ring.map_width || !g_ring.map_height || (size_t)g_ring.map_stride * g_ring.map_height > g_ring.map_bytes) return false;
  *opaque = *clear = *between = 0;
  for (unsigned y = 0; y < 27; y++)
    for (unsigned x = 0; x < 48; x++) {
      uint8_t a = pixels[(size_t)((2 * y + 1) * g_ring.map_height / 54) * g_ring.map_stride + (size_t)((2 * x + 1) * g_ring.map_width / 96) * 4 + 3];
      if (a == 255) ++*opaque; else if (!a) ++*clear; else ++*between;
    }
  return true;
}

static void ring_alpha_row(void)
{
  unsigned opaque, clear, between;
  if (!ring_alpha_count(&opaque, &clear, &between)) return;
  LOGI("screen: alpha of the shown frame: %u opaque, %u clear, %u between of %u points", opaque, clear, between, 48u * 27u);
}

// How many of the 1296 points of the frame shown last are opaque (what only dims the room is not counted); -1 with no own-buffers frame, or one that carries no alpha.
JNIEXPORT jint JNICALL Java_com_asoft_ios_HostedScreen_nCovered(JNIEnv *env, jclass type, jlong handle)
{
  (void)env; (void)type;
  struct context *c = (struct context *)(intptr_t)handle;
  if (!c || !c->translucent) return -1;
  unsigned opaque, clear, between;
  pthread_mutex_lock(&g_ring.lock);
  bool told = ring_alpha_count(&opaque, &clear, &between);
  pthread_mutex_unlock(&g_ring.lock);
  return told ? (jint)opaque : -1;
}

// The view's size changed (UI thread): the frame is fitted again; with no layer yet the size is kept for when it exists.
JNIEXPORT void JNICALL Java_com_asoft_ios_HostedScreen_nSetViewSize(JNIEnv *env, jclass type, jlong handle, jint width, jint height)
{
  (void)env; (void)type;
  struct context *c = (struct context *)(intptr_t)handle;
  if (!c || width <= 0 || height <= 0) return;
  pthread_mutex_lock(&c->layer_lock);
  c->view_w = (uint32_t)width;
  c->view_h = (uint32_t)height;
  if (c->layer) ring_place(c);
  pthread_mutex_unlock(&c->layer_lock);
}

// The quarter turns clockwise the frame is shown at; kept for when the layer exists. Before nRun: the copy path reads it once.
JNIEXPORT void JNICALL Java_com_asoft_ios_HostedScreen_nSetTurn(JNIEnv *env, jclass type, jlong handle, jint turn)
{
  (void)env; (void)type;
  struct context *c = (struct context *)(intptr_t)handle;
  if (!c) return;
  pthread_mutex_lock(&c->layer_lock);
  c->turn = (int)turn & 3;
  if (c->layer) ring_place(c);
  pthread_mutex_unlock(&c->layer_lock);
}

// Answer to the ready message; skips flushes. 0 with *count, or -ETIMEDOUT, -ECANCELED (stop), -ECONNRESET, -errno.
static int ring_wait_answer(struct context *c, uint32_t *count)
{
  uint64_t end = now_ns() + (uint64_t)RING_ANSWER_MS * 1000000ull;
  for (;;) {
    uint64_t now = now_ns();
    if (now >= end) return -ETIMEDOUT;
    struct pollfd p[2] = { { c->fd, POLLIN, 0 }, { c->evfd, POLLIN, 0 } };
    int ready = poll(p, 2, (int)((end - now) / 1000000ull) + 1);
    if (ready < 0 && errno == EINTR) continue;
    if (ready < 0) return -errno;
    if (c->stop || (p[1].revents & POLLIN)) return -ECANCELED;
    if (!ready) return -ETIMEDOUT;
    struct xhd_message m;
    ssize_t n = recv(c->fd, &m, sizeof m, MSG_DONTWAIT);
    if (n < 0 && (errno == EAGAIN || errno == EINTR)) continue;
    if (n < 0) return -errno;
    if (n == 0) return -ECONNRESET;
    if (n == (ssize_t)sizeof m && !memcmp(m.magic, "XHDA", 4)) { *count = m.a; return 0; }
  }
}

// ---- frame pacing: the panel's vsync times for xnuhost (asoft-pacing) -----------------------------------------------------
// xnuhost asks for them (XHDW, only with asoft-pacing on; an engine without it never does) and holds a frame that would share a
// panel refresh with the one before it until the next refresh's window. It needs to know where the panel's refreshes are: a thread of
// its own with a Looper asks Choreographer's frame timeline (Android 13) every interval for the expected present time of the frame
// it is about to produce, which is a point of the panel's present grid, and sends it as { "XHDV", low, high of CLOCK_MONOTONIC ns, period, 0 }
// (period: the frame timelines' spacing in ns, the panel's period as surfaceflinger's vsync model has it; 0 where there is one
// timeline). One Choreographer callback every 100 ms is cheap: it does not keep the app on the vsync cadence. The same message gives
// the panel's rate, which the layer then votes for (setFrameRate), so that the panel does not settle on a lower mode while the guest
// draws. With flags 1 in XHDW (asoft-vsync-lock) the same thread also sends the present reports (XHDT, above).
typedef struct AChoreographerFrameCallbackData_ AChoreographerFrameCallbackData_;
typedef void (*pace_vsync_cb)(const AChoreographerFrameCallbackData_ *, void *);
static struct {
  pthread_t thread;
  bool running;
  volatile int stop, done;
  int interval_ms;
  uint32_t gen;
  unsigned long sent;
  void *(*choreographer)(void);
  void (*post)(void *, pace_vsync_cb, void *);
  size_t (*preferred)(const AChoreographerFrameCallbackData_ *);
  int64_t (*present)(const AChoreographerFrameCallbackData_ *, size_t);
  size_t (*length)(const AChoreographerFrameCallbackData_ *);   // NULL: no period hint
  uint32_t last_period;
} g_pace;

static void pace_on_vsync(const AChoreographerFrameCallbackData_ *data, void *arg)
{
  (void)arg;
  const int64_t t = g_pace.present(data, g_pace.preferred(data));
  uint32_t period = 0;
  const size_t n = g_pace.length ? g_pace.length(data) : 0;
  if (n >= 2) {
    const int64_t first = g_pace.present(data, 0), last = g_pace.present(data, n - 1);
    const int64_t p = (last - first) / (int64_t)(n - 1);
    if (p >= 2000000 && p <= 50000000) period = (uint32_t)p;
  }
  struct xhd_message m = { { 'X', 'H', 'D', 'V' }, (uint32_t)(uint64_t)t, (uint32_t)((uint64_t)t >> 32), period, 0 };
  pthread_mutex_lock(&g_ring.lock);
  if (g_ring.fd >= 0 && (g_ring.gen & 0xffff) == (g_pace.gen & 0xffff) && t > 0) {
    if (send(g_ring.fd, &m, sizeof m, MSG_NOSIGNAL | MSG_DONTWAIT) == (ssize_t)sizeof m) g_pace.sent++;
    if (g_pace.sent == 1) LOGI("screen: pacing: the first vsync time sent to xnuhost: %lld ns (CLOCK_MONOTONIC; now %llu), period %u ns",
                               (long long)t, (unsigned long long)now_ns(), period);
    else if (period && g_pace.last_period && (period > g_pace.last_period + g_pace.last_period / 50 || period + period / 50 < g_pace.last_period))
      LOGI("screen: pacing: the panel's period is now %u ns (was %u)", period, g_pace.last_period);
  }
  pthread_mutex_unlock(&g_ring.lock);
  if (period) g_pace.last_period = period;
  g_pace.done = 1;
}

static void *pace_main(void *arg)
{
  (void)arg;
  ALooper_prepare(0);
  void *choreographer = g_pace.choreographer();
  if (!choreographer) { LOGE("screen: pacing: no Choreographer on the pacing thread"); return NULL; }
  while (!g_pace.stop) {
    uint64_t t0 = now_ns();
    g_pace.done = 0;
    g_pace.post(choreographer, pace_on_vsync, NULL);
    while (!g_pace.done && !g_pace.stop && now_ns() - t0 < 1000000000ull) {
      ALooper_pollOnce(g_present.on ? 5 : 20, NULL, NULL, NULL);
      if (g_present.on) present_poll();
    }
    while (!g_pace.stop && now_ns() - t0 < (uint64_t)g_pace.interval_ms * 1000000ull) {
      usleep(5000);
      if (g_present.on) present_poll();
    }
  }
  return NULL;
}

// The vote for the panel's rate on the layer, and the vsync thread. Once per ring (a second XHDW is ignored). flags 1: present
// reports as well (asoft-vsync-lock).
static void pace_start(ASurfaceControl *layer, uint32_t gen, uint32_t interval_ms, uint32_t hz, uint32_t flags)
{
  if (g_pace.running) return;
  typedef void (*set_rate_fn)(ASurfaceTransaction *, ASurfaceControl *, float, int8_t, int8_t);
  set_rate_fn set_rate = (set_rate_fn)dlsym(RTLD_DEFAULT, "ASurfaceTransaction_setFrameRateWithChangeStrategy");
  if (set_rate && hz >= 24 && hz <= 240) {
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    if (t) {
      set_rate(t, layer, (float)hz, 0 /* ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_DEFAULT */, 0 /* only if seamless */);
      ASurfaceTransaction_apply(t);
      ASurfaceTransaction_delete(t);
      LOGI("screen: pacing: the layer votes for %u Hz", hz);
    }
  } else LOGI("screen: pacing: no frame rate vote (%s)", set_rate ? "no rate" : "ASurfaceTransaction_setFrameRateWithChangeStrategy is missing");
  g_pace.choreographer = (void *(*)(void))dlsym(RTLD_DEFAULT, "AChoreographer_getInstance");
  g_pace.post = (void (*)(void *, pace_vsync_cb, void *))dlsym(RTLD_DEFAULT, "AChoreographer_postVsyncCallback");
  g_pace.preferred = (size_t (*)(const AChoreographerFrameCallbackData_ *))dlsym(RTLD_DEFAULT, "AChoreographerFrameCallbackData_getPreferredFrameTimelineIndex");
  g_pace.present = (int64_t (*)(const AChoreographerFrameCallbackData_ *, size_t))dlsym(RTLD_DEFAULT, "AChoreographerFrameCallbackData_getFrameTimelineExpectedPresentationTimeNanos");
  g_pace.length = (size_t (*)(const AChoreographerFrameCallbackData_ *))dlsym(RTLD_DEFAULT, "AChoreographerFrameCallbackData_getFrameTimelinesLength");
  if (!g_pace.choreographer || !g_pace.post || !g_pace.preferred || !g_pace.present) {
    LOGI("screen: pacing: Choreographer's frame timeline is not in this Android (13 and later have it): no vsync times, xnuhost names every frame at once");
    return;
  }
  g_pace.stop = 0;
  g_pace.gen = gen;
  g_pace.sent = 0;
  g_pace.last_period = 0;
  g_pace.interval_ms = interval_ms >= 20 && interval_ms <= 2000 ? (int)interval_ms : 100;
  present_end();                                   // a completion that came after the last ring's end left its fence queued
  pthread_mutex_lock(&g_present.lock);
  g_present.sent = g_present.unlatched = g_present.dropped = 0;
  pthread_mutex_unlock(&g_present.lock);
  g_present.on = (flags & 1) != 0;
  if (pthread_create(&g_pace.thread, NULL, pace_main, NULL)) { g_present.on = 0; LOGE("screen: pacing: the vsync thread: %s", strerror(errno)); return; }
  g_pace.running = true;
  LOGI("screen: pacing: vsync times every %d ms for xnuhost%s", g_pace.interval_ms,
       g_present.on ? ", and every frame's present time (the vsync lock)" : "");
}

static void pace_stop(void)
{
  if (!g_pace.running) return;
  g_pace.stop = 1;
  pthread_join(g_pace.thread, NULL);
  g_pace.running = false;
  const int presents = g_present.on;
  present_end();
  LOGI("screen: pacing: %lu vsync times were sent", g_pace.sent);
  if (presents) LOGI("screen: pacing: %lu present times were sent, %lu frames not latched, %lu presents not read", g_present.sent, g_present.unlatched, g_present.dropped);
}

// ---- visionOS in goggles (goggles.c) -------------------------------------------------------------------------------------
// The frame's own buffer is read by the GPU and a buffer of the view's size, both eyes' pictures in it, goes on the layer instead,
// in the same transaction the frame would have had and at once: with the draw's fence, so nothing here waits for the GPU. The
// frame's buffer goes back to xnuhost with the fence of that reading. The present reports are the frame's as before.
struct goggles_shown { void *ring, *picture; };

// Without setBufferWithRelease: the picture before this one is free once this one is presented.
static struct { pthread_mutex_t lock; void *before; } g_goggles_shown = { .lock = PTHREAD_MUTEX_INITIALIZER };

static void goggles_on_complete(void *context, ASurfaceTransactionStats *stats)
{
  struct goggles_shown *s = context;
  pthread_mutex_lock(&g_ring.lock);
  int fence = g_ring.layer ? ASurfaceTransactionStats_getPreviousReleaseFenceFd(stats, g_ring.layer) : -1;
  pthread_mutex_unlock(&g_ring.lock);
  pthread_mutex_lock(&g_goggles_shown.lock);
  void *before = g_goggles_shown.before;
  g_goggles_shown.before = s->picture;
  pthread_mutex_unlock(&g_goggles_shown.lock);
  if (before) goggles_release(before, fence);
  else if (fence >= 0) close(fence);
  ring_on_complete(s->ring, stats);
  free(s);
}

// Draws and shows buffer index. fresh: xnuhost has just named it, and gets it back here (it is not told again for a picture drawn
// anew). 0, GOGGLES_NONE_FREE (nothing shown; a fresh buffer is back at xnuhost all the same), or negative.
static int ring_show_goggles(struct context *c, ASurfaceControl *layer, AHardwareBuffer *buffer, unsigned index, uint32_t gen, uint32_t seq,
                             bool fresh, ring_set_release_fn set_release)
{
  struct goggles_picture picture;
  const int result = goggles_draw(buffer, index, fresh ? now_ns() : 0, c->translucent, &picture);
  if (result < 0) return result;
  if (fresh) {
    pthread_mutex_lock(&g_ring.lock);
    if (g_ring.fd >= 0) ring_send_release(index, seq, result == 0 ? picture.read : -1);
    pthread_mutex_unlock(&g_ring.lock);
  }
  if (result) return result;
  if (picture.read >= 0) close(picture.read);
  ASurfaceTransaction *t = ASurfaceTransaction_create();
  struct goggles_shown *shown = set_release ? NULL : malloc(sizeof *shown);
  if (!t || (!set_release && !shown)) {
    LOGE("screen: goggles: no transaction");
    if (t) ASurfaceTransaction_delete(t);
    free(shown);
    goggles_release(picture.context, picture.ready);
    return 0;
  }
  void *context = (void *)ring_context(index, gen, seq);
  if (set_release) {
    set_release(t, layer, picture.buffer, picture.ready, picture.context, goggles_release);
    if (g_present.on && fresh) ASurfaceTransaction_setOnComplete(t, context, ring_on_present);
  } else {
    *shown = (struct goggles_shown){ context, picture.context };
    ASurfaceTransaction_setBuffer(t, layer, picture.buffer, picture.ready);
    ASurfaceTransaction_setOnComplete(t, shown, goggles_on_complete);
  }
  ARect whole = { 0, 0, (int32_t)picture.width, (int32_t)picture.height };
  pthread_mutex_lock(&c->layer_lock);
  ARect view = { 0, 0, (int32_t)(c->view_w ? c->view_w : picture.width), (int32_t)(c->view_h ? c->view_h : picture.height) };
  c->goggles = true;
  ASurfaceTransaction_setGeometry(t, layer, &whole, &view, 0);
  ASurfaceTransaction_apply(t);
  pthread_mutex_unlock(&c->layer_lock);
  ASurfaceTransaction_delete(t);
  return 0;
}

// The goggles are off: the layer has the frame's shape again, and buffer (NULL: none was shown yet) until the next frame. xnuhost
// may have the buffer back already and write into it; that is one frame at the most.
static void ring_leave_goggles(struct context *c, ASurfaceControl *layer, AHardwareBuffer *buffer)
{
  ASurfaceTransaction *t = ASurfaceTransaction_create();
  pthread_mutex_lock(&c->layer_lock);
  c->goggles = false;
  if (t) {
    if (buffer) ASurfaceTransaction_setBuffer(t, layer, buffer, -1);
    if (c->view_w && c->view_h) ring_geometry(c, t);
    ASurfaceTransaction_apply(t);
  }
  pthread_mutex_unlock(&c->layer_lock);
  if (t) ASurfaceTransaction_delete(t);
  pthread_mutex_lock(&g_goggles_shown.lock);
  g_goggles_shown.before = NULL;
  pthread_mutex_unlock(&g_goggles_shown.lock);
  goggles_end();
}

// RING_UNSUPPORTED (nothing of the ring is left behind, the socket is still good for nRun), else as nRun.
JNIEXPORT jint JNICALL Java_com_asoft_ios_HostedScreen_nRunRing(JNIEnv *env, jclass type, jlong handle, jobject surface, jobject surface_control)
{
  (void)type;
  struct context *c = (struct context *)(intptr_t)handle;
  if (!c) return -1;
  const struct xhd_frame *f = &c->frame;
  ring_from_java_fn from_java = (ring_from_java_fn)dlsym(RTLD_DEFAULT, "ASurfaceControl_fromJava");
  ring_set_release_fn set_release = (ring_set_release_fn)dlsym(RTLD_DEFAULT, "ASurfaceTransaction_setBufferWithRelease");
  const char *parent_how = "the view's window";

  // The layer first: when there is none, nothing has been told to xnuhost.
  ASurfaceControl *layer = NULL;
  ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
  if (window) {
    layer = ASurfaceControl_createFromWindow(window, "hosted screen");
    ANativeWindow_release(window);
  }
  if (!layer && from_java && surface_control) {
    ASurfaceControl *parent = from_java(env, surface_control);
    if (parent) { layer = ASurfaceControl_create(parent, "hosted screen"); ASurfaceControl_release(parent); }
    parent_how = "the view's SurfaceControl";
  }
  if (!layer) return ring_unsupported("no child layer on the view");

  AHardwareBuffer *buffers[RING_BUFFERS] = { 0 };
  const uint8_t *maps[RING_BUFFERS] = { 0 };       // read-only, for the small picture; NULL where a map failed
  size_t map_bytes = 0;
  uint32_t map_stride = 0;
  unsigned made = 0;
  int result = RING_UNSUPPORTED;
  bool taken = false, gone = false;
  const char *why = NULL;
  char why_text[160];
  // R,G,B,A, written by xnuhost's CPU in that order (XHD_BUFFER_RGBX: it swaps the guest's B and R as it copies) and read
  // by the composer or, when surfaceflinger composes the layer itself, by its RenderEngine. Not B,G,R,A: Android 16's first
  // release aborts in its GLES RenderEngine on such a buffer (xhd.h, #979).
  for (; made < RING_BUFFERS; made++) {
    struct hwbuf hb;
    char failed[128];
    if (hwbuf_alloc(&hb, f->width, f->height, AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN | AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY |
                    AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE, failed, sizeof failed)) {
      snprintf(why_text, sizeof why_text, "buffer %u: %s", made, failed);
      why = why_text;
      break;
    }
    buffers[made] = hb.buffer;
    const uint32_t stride = hb.stride;
    struct xhd_message b = { { 'X', 'H', 'D', 'B' }, made | XHD_BUFFER_RGBX, hb.width, hb.height, stride };
    int error = xhd_send_fd(c->fd, &b, hb.fd);
    // (every buffer has the first one's layout, or it is not mapped: the picture reads them with one stride)
    if (!error && (made == 0 || ((size_t)stride * hb.height == map_bytes && stride == map_stride))) {
      void *view = mmap(NULL, (size_t)stride * hb.height, PROT_READ, MAP_SHARED, hb.fd, 0);
      if (view != MAP_FAILED) { maps[made] = view; map_bytes = (size_t)stride * hb.height; map_stride = stride; }
    }
    const off_t size = hb.size;
    hwbuf_close_fd(&hb);
    if (error == -EPIPE || error == -ECONNRESET) { result = 0; gone = true; made++; break; }      // xnuhost is on to its other panel: connect again
    if (error) { snprintf(why_text, sizeof why_text, "buffer %u not sent: %s", made, strerror(-error)); why = why_text; made++; break; }
    if (made == 0)
      LOGI("screen: ring: %ux%u R,G,B,A buffers, stride %u, %lld bytes each, dma-buf from %s", hb.width, hb.height, stride / 4, (long long)size,
           hwbuf_source());
  }
  if (!why && !gone) {
    struct xhd_message go = { { 'X', 'H', 'D', 'G' }, made, 0, 0, 0 };
    uint32_t answered = 0;
    int error = xhd_send_fd(c->fd, &go, -1);
    if (!error) error = ring_wait_answer(c, &answered);
    if (error == -ECANCELED) result = 1;
    else if (error == -ECONNRESET || error == -EPIPE) result = 0;
    else if (error) { snprintf(why_text, sizeof why_text, "no answer to the buffers: %s", strerror(-error)); why = why_text; }
    else if (answered != made) why = "xnuhost did not take the buffers (an older xnuhost, or one without R,G,B,A buffers)";
    else taken = true;
  }
  if (!taken) {
    for (unsigned i = 0; i < RING_BUFFERS; i++) if (maps[i]) munmap((void *)maps[i], map_bytes);
    for (unsigned i = 0; i < made; i++) if (buffers[i]) AHardwareBuffer_release(buffers[i]);
    ring_drop_layer(layer);
    if (why) return ring_unsupported("%s", why);
    LOGI("screen: ring: %s during the handshake", result == 0 ? "the socket closed" : "asked to stop");
    return result;
  }

  pthread_mutex_lock(&g_ring.lock);
  g_ring.fd = c->fd;
  g_ring.gen++;
  g_ring.layer = layer;
  g_ring.shown = g_ring.back = 0;
  g_ring.current = -1;
  memset(g_ring.held, 0, sizeof g_ring.held);
  memcpy(g_ring.map, maps, sizeof g_ring.map);
  g_ring.map_bytes = map_bytes;
  g_ring.map_stride = map_stride;
  g_ring.map_width = f->width;
  g_ring.map_height = f->height;
  g_ring.last = -1;
  uint32_t gen = g_ring.gen;
  pthread_mutex_unlock(&g_ring.lock);
  pthread_mutex_lock(&c->layer_lock);
  c->layer = layer;
  ring_place(c);
  pthread_mutex_unlock(&c->layer_lock);
  LOGI("screen: display path: own buffers (%u, %s, layer under %s): xnuhost writes the frames into them", made,
       set_release ? "setBufferWithRelease" : "setBuffer + setOnComplete", parent_how);

  unsigned long frames = 0;
  uint64_t since = now_ns(), noted_shown = 0, noted_back = 0;
  uint64_t received = 0, sequence_gaps = 0, max_sequence_gap = 0, coalesced = 0;
  uint64_t last_message_ns = 0, max_message_interval_ns = 0;
  const int goggles = goggles_fd();
  bool again = goggles_wanted();                   // the goggles' picture is to be drawn anew from the buffer shown last
  int last = -1;                                   // that buffer
  uint32_t last_seq = 0;
  bool have_sequence = false;
  for (;;) {
    struct pollfd fds[3] = { { c->fd, POLLIN, 0 }, { c->evfd, POLLIN, 0 }, { goggles, POLLIN, 0 } };
    int ready = poll(fds, 3, again && last >= 0 ? 2 : -1);
    if (ready < 0 && errno != EINTR) { result = -3; break; }
    if (c->stop || (ready > 0 && (fds[1].revents & POLLIN))) { result = 1; break; }
    if (ready > 0 && (fds[2].revents & POLLIN)) { goggles_seen(); again = true; }
    if (again && !(ready > 0 && fds[0].revents)) {   // (a new frame that is there already is drawn instead)
      if (!goggles_wanted()) {
        if (c->goggles) ring_leave_goggles(c, layer, last >= 0 ? buffers[last] : NULL);
        again = false;
      } else if (last >= 0)
        again = ring_show_goggles(c, layer, buffers[last], (unsigned)last, gen, last_seq, false, set_release) == GOGGLES_NONE_FREE;
      continue;
    }
    struct xhd_message m;
    ssize_t n = recv(c->fd, &m, sizeof m, MSG_DONTWAIT);
    if (n < 0 && (errno == EAGAIN || errno == EINTR)) continue;
    if (n <= 0) { result = 0; break; }
    if (n == (ssize_t)sizeof m && !memcmp(m.magic, "XHD1", 4)) { LOGI("screen: ring: a new hello: connecting again"); result = 0; break; }
    if (n == (ssize_t)sizeof m && !memcmp(m.magic, "XHDW", 4)) { pace_start(layer, gen, m.a, m.b, m.c); continue; }
    if (n != (ssize_t)sizeof m || memcmp(m.magic, "XHDS", 4) || m.a >= made) continue;          // flushes: the memfd's, not shown now

    // Keep only the newest frame that has not yet been submitted to SurfaceFlinger. Older queued
    // frames have never been sampled by the compositor, so they can be returned immediately without
    // a release fence. This prevents a slow Android compositor from displaying a growing backlog.
    unsigned index = m.a;
    uint32_t seq = m.b;
    for (;;) {
      const uint64_t message_ns = now_ns();
      received++;
      if (have_sequence) {
        const uint32_t delta = seq - last_seq;
        if (delta > 1 && delta < 0x80000000u) {
          const uint64_t gap = (uint64_t)delta - 1;
          sequence_gaps += gap;
          if (gap > max_sequence_gap) max_sequence_gap = gap;
        }
      }
      if (last_message_ns && message_ns - last_message_ns > max_message_interval_ns)
        max_message_interval_ns = message_ns - last_message_ns;
      last_message_ns = message_ns;
      have_sequence = true;
      last_seq = seq;

      struct xhd_message next;
      ssize_t more = recv(c->fd, &next, sizeof next, MSG_DONTWAIT);
      if (more < 0 && (errno == EAGAIN || errno == EINTR)) break;
      if (more <= 0) { result = 0; gone = true; break; }
      if (more == (ssize_t)sizeof next && !memcmp(next.magic, "XHD1", 4)) {
        LOGI("screen: ring: a new hello: connecting again");
        result = 0;
        gone = true;
        break;
      }
      if (more == (ssize_t)sizeof next && !memcmp(next.magic, "XHDW", 4)) {
        pace_start(layer, gen, next.a, next.b, next.c);
        continue;
      }
      if (more != (ssize_t)sizeof next || memcmp(next.magic, "XHDS", 4) || next.a >= made) continue;

      // This pending frame was never attached to a SurfaceControl transaction: no compositor
      // release fence is needed. Return it before replacing it with the newer queued frame.
      pthread_mutex_lock(&g_ring.lock);
      ring_send_release(index, seq, -1);
      pthread_mutex_unlock(&g_ring.lock);
      coalesced++;
      index = next.a;
      seq = next.b;
    }
    if (gone) break;
    last = (int)index;
    if (goggles_wanted()) {
      int shown = ring_show_goggles(c, layer, buffers[index], index, gen, seq, true, set_release);
      again = shown == GOGGLES_NONE_FREE;
      if (shown >= 0) {
        pthread_mutex_lock(&g_ring.lock);
        g_ring.shown++;
        g_ring.last = (int)index;
        pthread_mutex_unlock(&g_ring.lock);
        __atomic_add_fetch(&c->frames, 1, __ATOMIC_RELAXED);
        frames++;
        continue;
      }
    }                                              // (this phone cannot: the frame is shown as it is)
    if (c->goggles) ring_leave_goggles(c, layer, NULL);
    ASurfaceTransaction *t = ASurfaceTransaction_create();
    if (!t) { LOGE("screen: ring: no transaction"); continue; }
    void *context = (void *)ring_context(index, gen, seq);
    if (set_release) {
      set_release(t, layer, buffers[index], -1, context, ring_on_release);
      if (g_present.on) ASurfaceTransaction_setOnComplete(t, context, ring_on_present);   // the vsync lock's present report
    } else {
      pthread_mutex_lock(&g_ring.lock);
      g_ring.held[index] = true;
      g_ring.held_seq[index] = seq;
      pthread_mutex_unlock(&g_ring.lock);
      ASurfaceTransaction_setBuffer(t, layer, buffers[index], -1);
      ASurfaceTransaction_setOnComplete(t, context, ring_on_complete);
    }
    ASurfaceTransaction_apply(t);
    ASurfaceTransaction_delete(t);
    pthread_mutex_lock(&g_ring.lock);
    g_ring.shown++;
    g_ring.last = (int)index;
    pthread_mutex_unlock(&g_ring.lock);
    __atomic_add_fetch(&c->frames, 1, __ATOMIC_RELAXED);
    if (frames++ == 0) LOGI("screen: ring: first frame shown from buffer %u", index);
    uint64_t now = now_ns();
    if (now - since >= STAT_NS) {
      pthread_mutex_lock(&g_ring.lock);
      uint64_t shown = g_ring.shown, back = g_ring.back;
      if (c->translucent) ring_alpha_row();
      pthread_mutex_unlock(&g_ring.lock);
      LOGI("screen: ring: %llu frames shown in %.1f s, %llu buffers given back",
           (unsigned long long)(shown - noted_shown), (double)(now - since) / 1e9,
           (unsigned long long)(back - noted_back));
      LOGI("screen: ring: received=%llu coalesced=%llu sequence-gaps=%llu max-gap=%llu max-message-interval=%.2f ms",
           (unsigned long long)received, (unsigned long long)coalesced, (unsigned long long)sequence_gaps,
           (unsigned long long)max_sequence_gap, (double)max_message_interval_ns / 1e6);
      noted_shown = shown; noted_back = back;
      received = coalesced = sequence_gaps = max_sequence_gap = max_message_interval_ns = 0;
      last_message_ns = 0;
      have_sequence = false;
      since = now;
    }
  }

  // Late callbacks send nothing from here on; releasing the layer removes it from the view's.
  pace_stop();
  goggles_end();
  pthread_mutex_lock(&g_goggles_shown.lock);
  g_goggles_shown.before = NULL;
  pthread_mutex_unlock(&g_goggles_shown.lock);
  pthread_mutex_lock(&g_ring.lock);
  g_ring.fd = -1;
  g_ring.layer = NULL;
  g_ring.last = -1;
  memset(g_ring.map, 0, sizeof g_ring.map);        // a picture is read under this lock: none reads the maps after it
  pthread_mutex_unlock(&g_ring.lock);
  for (unsigned i = 0; i < RING_BUFFERS; i++) if (maps[i]) munmap((void *)maps[i], map_bytes);
  pthread_mutex_lock(&c->layer_lock);
  c->layer = NULL;
  c->goggles = false;
  pthread_mutex_unlock(&c->layer_lock);
  ring_drop_layer(layer);
  for (unsigned i = 0; i < made; i++) AHardwareBuffer_release(buffers[i]);     // the transactions hold their own references
  LOGI("screen: %s after %lu frames in the own buffers", result == 0 ? "the socket closed" : result == 1 ? "asked to stop" : "error", frames);
  return result;
}
