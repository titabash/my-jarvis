package dev.aurapilot

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/** Lets the user choose this app as Android's assistant, which is what holding the glasses' Home button calls. */
class Assistant : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        // The Muse asks for the screen itself when it needs it, so never let the system hand over what is shown.
        setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
        isOn = true
    }
    override fun onShutdown() { isOn = false; super.onShutdown() }
    override fun onDestroy() { isOn = false; super.onDestroy() }

    internal companion object {
        /** Chosen as the assistant, so talking goes on without any of our screens open. */
        @Volatile var isOn = false
            private set
    }
}

class AssistantSessions : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?) = object : VoiceInteractionSession(this) {
        // The core that shows a recording is an overlay of ours: what is drawn here stays out of sight on the Aura.
        override fun onPrepareShow(args: Bundle?, showFlags: Int) = setUiEnabled(false)
        override fun onShow(args: Bundle?, showFlags: Int) {
            super.onShow(args, showFlags)
            Muse.get(this@AssistantSessions).called("assistant")
            hide()
        }
    }
}

/** Android requires an assistant to name one. It has no intent filter, so dictation keeps using the system's own. */
class NoRecognition : RecognitionService() {
    override fun onStartListening(intent: Intent?, callback: Callback) = callback.error(SpeechRecognizer.ERROR_CLIENT)
    override fun onCancel(callback: Callback) = Unit
    override fun onStopListening(callback: Callback) = Unit
}
