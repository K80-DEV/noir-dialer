package dev.k80.noir.dialer.link;

import android.os.ParcelFileDescriptor;

/** Between NOIR Dialer and its helper. Only add at the end: the two apps are updated separately. */
interface IPhoneHelper {
    /** Which of the calls below this helper knows. */
    int version() = 1;
    /** 0 ready, 1 Shizuku or Shevery is not running, 2 it does not allow the helper yet. */
    int state() = 2;
    /** Writes the sound of the call into the file. Answers "" or what went wrong. */
    String record(String id, in ParcelFileDescriptor file, boolean wav, int rate, int gain) = 3;
    /** Finishes the file. Answers "" or what went wrong. */
    String stop(String id) = 4;
    // Since version 2:
    /** Whether an agent can speak in the present call. */
    boolean canTalk() = 5;
    /** Writes only the other side's voice into the pipe, 16-bit mono, until stopListening. Answers "" or what went wrong. */
    String listen(in ParcelFileDescriptor pipe, int rate) = 6;
    void stopListening() = 7;
    /** Speaks 16-bit mono sound from the pipe to the other side, and returns when all was played. Answers "" or what went wrong. */
    String speak(in ParcelFileDescriptor pipe, int rate) = 8;
    // Since version 3:
    /** Falls silent at once, because the other side has begun to speak. */
    void stopSpeaking() = 9;
    // Since version 4:
    /** Agent audio readiness: 0 ready, 1 manager unavailable, 2 permission denied, 3 user service unavailable. */
    int agentAccess() = 10;
    // Since version 5:
    /** Replaces this helper with an APK the dialer already checked. Answers "" or what went wrong. */
    String installUpdate(in ParcelFileDescriptor apk, String sha256, long versionCode) = 11;
}
