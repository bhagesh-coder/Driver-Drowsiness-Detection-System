package com.example.arduinoreceiver

/**
 * Interface to communicate drowsiness detection events back to the main activity.
 */
interface DrowsinessListener {
    /**
     * Called when drowsiness is confirmed (eyes closed for too long).
     */
    fun onDrowsinessDetected()

    /**
     * Called to update the status text (e.g., Awake, Drowsy count, EAR).
     */
    fun onStatusUpdate(status: String, message: String)
}