package dev.k80.noir.dialer.helper;

import android.os.ParcelFileDescriptor;

/** Runs with the rights of the shell. */
interface ICallSound {
    void destroy() = 16777114;
    /** What this phone offers during the present call, one "name=value" per line. */
    String look() = 1;
    /** Writes 16-bit mono sound of the call into the pipe until stop. Answers "" or what went wrong. */
    String listen(in ParcelFileDescriptor pipe, int source, int rate) = 2;
    void stopListening() = 3;
    /** Plays 16-bit mono sound from the pipe to the other side. Returns when all was played. Answers "" or what went wrong. */
    String speak(in ParcelFileDescriptor pipe, int rate) = 4;
    /** Both voices for a recording. It runs beside listen. */
    String listenBoth(in ParcelFileDescriptor pipe, int rate) = 5;
    void stopRecording() = 6;
    /** Falls silent at once, because the other side has begun to speak. */
    void stopSpeaking() = 7;
    /** Puts the checked APK the helper handed over in place. Answers "" or what went wrong. */
    String installUpdate(in ParcelFileDescriptor apk) = 8;
}
