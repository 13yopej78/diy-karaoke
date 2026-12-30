// Plays a MIDI file through a SoundFont (.sf2) using TinySoundFont (MIT licence).
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#define TSF_IMPLEMENTATION
#include "tsf.h"
#define TML_IMPLEMENTATION
#include "tml.h"

typedef struct {
    tsf* font;           // shared, owned by Java side (one loaded SoundFont)
    tml_message* head;
    tml_message* cur;
    double msec;         // song position in milliseconds (original tempo)
    double tempo;        // 1.0 = normal
    int transpose;       // semitones
    int rate;
} Player;

static int drum(int ch) { return ch == 9; }

static void apply(Player* p, tml_message* m, int sound) {
    tsf* f = p->font;
    switch (m->type) {
        case TML_PROGRAM_CHANGE:
            tsf_channel_set_presetnumber(f, m->channel, m->program, drum(m->channel));
            break;
        case TML_NOTE_ON:
            if (sound) tsf_channel_note_on(f, m->channel, m->key + (drum(m->channel) ? 0 : p->transpose), m->velocity / 127.0f);
            break;
        case TML_NOTE_OFF:
            if (sound) tsf_channel_note_off(f, m->channel, m->key + (drum(m->channel) ? 0 : p->transpose));
            break;
        case TML_PITCH_BEND:
            tsf_channel_set_pitchwheel(f, m->channel, m->pitch_bend);
            break;
        case TML_CONTROL_CHANGE:
            tsf_channel_midi_control(f, m->channel, m->control, m->control_value);
            break;
        default:
            break;
    }
}

static void resetChannels(Player* p) {
    tsf_reset(p->font);
    for (int ch = 0; ch < 16; ch++) {
        tsf_channel_set_presetnumber(p->font, ch, 0, drum(ch));
        tsf_channel_set_volume(p->font, ch, 1.0f);
        tsf_channel_set_pitchrange(p->font, ch, 2.0f);
    }
    tsf_channel_set_bank_preset(p->font, 9, 128, 0);
}

JNIEXPORT jlong JNICALL Java_com_diykaraoke_tv_SoundFontPlayer_nLoadFont(JNIEnv* env, jclass c, jstring path, jint rate) {
    const char* s = (*env)->GetStringUTFChars(env, path, 0);
    tsf* f = tsf_load_filename(s);
    (*env)->ReleaseStringUTFChars(env, path, s);
    if (!f) return 0;
    tsf_set_output(f, TSF_STEREO_INTERLEAVED, rate, -6.0f);
    tsf_set_max_voices(f, 256);
    return (jlong)(intptr_t)f;
}

JNIEXPORT void JNICALL Java_com_diykaraoke_tv_SoundFontPlayer_nFreeFont(JNIEnv* env, jclass c, jlong font) {
    if (font) tsf_close((tsf*)(intptr_t)font);
}

JNIEXPORT jlong JNICALL Java_com_diykaraoke_tv_SoundFontPlayer_nCreate(JNIEnv* env, jclass c, jlong font, jbyteArray midi, jint rate) {
    if (!font) return 0;
    jsize n = (*env)->GetArrayLength(env, midi);
    jbyte* b = (*env)->GetByteArrayElements(env, midi, 0);
    tml_message* head = tml_load_memory(b, n);
    (*env)->ReleaseByteArrayElements(env, midi, b, JNI_ABORT);
    if (!head) return 0;
    Player* p = (Player*)calloc(1, sizeof(Player));
    p->font = (tsf*)(intptr_t)font;
    p->head = p->cur = head;
    p->tempo = 1.0;
    p->rate = rate;
    resetChannels(p);
    return (jlong)(intptr_t)p;
}

JNIEXPORT void JNICALL Java_com_diykaraoke_tv_SoundFontPlayer_nDestroy(JNIEnv* env, jclass c, jlong h) {
    Player* p = (Player*)(intptr_t)h;
    if (!p) return;
    tsf_note_off_all(p->font);
    tml_free(p->head);
    free(p);
}

/** Renders up to `frames` stereo frames. Returns frames rendered, 0 when the song has ended. */
JNIEXPORT jint JNICALL Java_com_diykaraoke_tv_SoundFontPlayer_nRender(JNIEnv* env, jclass c, jlong h, jshortArray out, jint frames) {
    Player* p = (Player*)(intptr_t)h;
    if (!p) return 0;
    if (!p->cur && tsf_active_voice_count(p->font) == 0) return 0;
    jshort* buf = (*env)->GetShortArrayElements(env, out, 0);
    const int block = 64;
    int done = 0;
    while (done < frames) {
        int n = frames - done < block ? frames - done : block;
        p->msec += n * (1000.0 / p->rate) * p->tempo;
        while (p->cur && p->msec >= p->cur->time) {
            apply(p, p->cur, 1);
            p->cur = p->cur->next;
        }
        tsf_render_short(p->font, buf + done * 2, n, 0);
        done += n;
    }
    (*env)->ReleaseShortArrayElements(env, out, buf, 0);
    return done;
}

JNIEXPORT void JNICALL Java_com_diykaraoke_tv_SoundFontPlayer_nSeek(JNIEnv* env, jclass c, jlong h, jdouble ms) {
    Player* p = (Player*)(intptr_t)h;
    if (!p) return;
    resetChannels(p);
    p->cur = p->head;
    while (p->cur && p->cur->time < ms) {
        apply(p, p->cur, 0); // keep instruments/controllers, skip notes
        p->cur = p->cur->next;
    }
    p->msec = ms;
}

JNIEXPORT void JNICALL Java_com_diykaraoke_tv_SoundFontPlayer_nSetTranspose(JNIEnv* env, jclass c, jlong h, jint semis) {
    Player* p = (Player*)(intptr_t)h;
    if (!p || p->transpose == semis) return;
    tsf_note_off_all(p->font);
    p->transpose = semis;
}

JNIEXPORT void JNICALL Java_com_diykaraoke_tv_SoundFontPlayer_nSetTempo(JNIEnv* env, jclass c, jlong h, jdouble tempo) {
    Player* p = (Player*)(intptr_t)h;
    if (p && tempo > 0.1) p->tempo = tempo;
}

JNIEXPORT jdouble JNICALL Java_com_diykaraoke_tv_SoundFontPlayer_nPosition(JNIEnv* env, jclass c, jlong h) {
    Player* p = (Player*)(intptr_t)h;
    return p ? p->msec : 0;
}
