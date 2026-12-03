#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

extern int64_t libvlc_clock(void);

typedef struct libvlc_media_player_t libvlc_media_player_t;
extern void libvlc_audio_set_callbacks(libvlc_media_player_t *, void (*)(void *, const void *, unsigned, int64_t),
    void (*)(void *,int64_t), void (*)(void *,int64_t), void (*)(void *,int64_t), void (*)(void *), void *);
extern void libvlc_audio_set_format_callbacks(libvlc_media_player_t *,
    int (*)(void **,char *,unsigned *,unsigned *), void (*)(void *));

typedef struct {
    JavaVM *vm;
    jobject object;
    jmethodID open, write, close, failed;
} owner_t;

typedef struct {
    JavaVM *vm;
    jmethodID write, close;
    jobject track;
    unsigned channels;
} session_t;

static JNIEnv *environment(JavaVM *vm, int *attached) {
    JNIEnv *env = NULL;
    jint status = (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6);
    *attached = status == JNI_EDETACHED;
    if (*attached) status = (*vm)->AttachCurrentThread(vm, &env, NULL);
    if (status != JNI_OK) return NULL;
    return env;
}

static void finish(JavaVM *vm, JNIEnv *env, int attached) {
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    if (attached) (*vm)->DetachCurrentThread(vm);
}

static int setup(void **opaque, char *format, unsigned *rate, unsigned *channels) {
    owner_t *owner = *opaque;
    int attached;
    JNIEnv *env = environment(owner->vm, &attached);
    if (env == NULL) return -1;
    unsigned count = *channels == 1 ? 1 : 2;
    session_t *session = calloc(1, sizeof(*session));
    if (session != NULL) {
        session->vm = owner->vm;
        session->write = owner->write;
        session->close = owner->close;
        session->channels = count;
        jobject track = (*env)->CallObjectMethod(env, owner->object, owner->open, (jint)*rate, (jint)count);
        if (track == NULL && !(*env)->ExceptionCheck(env) && *rate != 48000) {
            // Let VLC convert formats the connected Android output cannot accept.
            *rate = 48000;
            track = (*env)->CallObjectMethod(env, owner->object, owner->open, (jint)*rate, (jint)count);
        }
        if (track != NULL) {
            session->track = (*env)->NewGlobalRef(env, track);
            if (!session->track) {
                if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                (*env)->CallVoidMethod(env, track, owner->close);
            }
            (*env)->DeleteLocalRef(env, track);
        }
    }
    if (!session || !session->track) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        (*env)->CallVoidMethod(env, owner->object, owner->failed);
    }
    finish(owner->vm, env, attached);
    if (session == NULL || session->track == NULL) { free(session); return -1; }
    *opaque = session;
    *channels = count;
    memcpy(format, "S16N", 4);
    return 0;
}

static void play(void *opaque, const void *samples, unsigned frames, int64_t pts) {
    session_t *s = opaque;
    int attached;
    JNIEnv *env = environment(s->vm, &attached);
    if (env == NULL) return;
    jlong bytes = (jlong)frames * s->channels * 2;
    if (bytes > 0 && bytes <= INT32_MAX) {
        jobject buffer = (*env)->NewDirectByteBuffer(env, (void *)samples, bytes);
        if (buffer != NULL) {
            (*env)->CallVoidMethod(env, s->track, s->write, buffer, (jlong)(pts - libvlc_clock()));
            (*env)->DeleteLocalRef(env, buffer);
        }
    }
    finish(s->vm, env, attached);
}

static void cleanup(void *opaque) {
    session_t *s = opaque;
    int attached;
    JavaVM *vm = s->vm;
    JNIEnv *env = environment(vm, &attached);
    if (env != NULL) {
        (*env)->CallVoidMethod(env, s->track, s->close);
        (*env)->DeleteGlobalRef(env, s->track);
        finish(vm, env, attached);
    }
    free(s);
}

JNIEXPORT jlong JNICALL Java_org_videolan_vlc_gui_rtspwall_WallAudio_install(JNIEnv *env, jobject self, jlong player) {
    owner_t *o = calloc(1, sizeof(*o));
    if (o == NULL || player == 0) { free(o); return 0; }
    jclass cls = (*env)->GetObjectClass(env, self);
    jclass track = (*env)->FindClass(env, "org/videolan/vlc/gui/rtspwall/WallAudio$Track");
    if (cls == NULL || track == NULL) { free(o); return 0; }
    o->open = (*env)->GetMethodID(env,cls,"open","(II)Lorg/videolan/vlc/gui/rtspwall/WallAudio$Track;");
    o->write = (*env)->GetMethodID(env,track,"write","(Ljava/nio/ByteBuffer;J)V");
    o->close = (*env)->GetMethodID(env,track,"close","()V");
    o->failed = (*env)->GetMethodID(env,cls,"outputFailed","()V");
    if (!o->open || !o->write || !o->close || !o->failed || (*env)->GetJavaVM(env,&o->vm)!=JNI_OK) { free(o); return 0; }
    o->object = (*env)->NewGlobalRef(env, self);
    if (o->object == NULL) { free(o); return 0; }
    libvlc_media_player_t *mp = (libvlc_media_player_t *)(uintptr_t)player;
    libvlc_audio_set_callbacks(mp,play,NULL,NULL,NULL,NULL,o);
    libvlc_audio_set_format_callbacks(mp,setup,cleanup);
    return (jlong)(uintptr_t)o;
}

JNIEXPORT void JNICALL Java_org_videolan_vlc_gui_rtspwall_WallAudio_freeOwner(JNIEnv *env, jclass cls, jlong owner) {
    (void)cls;
    owner_t *o = (owner_t *)(uintptr_t)owner;
    (*env)->DeleteGlobalRef(env,o->object);
    free(o);
}
