# Driver Drowsiness Detection & Safety System

This project is an AI-based Driver Drowsiness Detection System designed to reduce road accidents caused by driver fatigue. The system uses an Android application with MediaPipe Face Mesh to monitor the driver's eye movements in real time and detect drowsiness using Eye Aspect Ratio (EAR) analysis.

When drowsiness is detected, the application sends commands to an Arduino-based safety module through Bluetooth communication. The system activates a buzzer alert and, if the driver does not respond within a specified time, automatically stops the vehicle motor.

To demonstrate the concept, we designed and built our own miniature car model integrated with Arduino, a DC motor, a motor driver, and safety control mechanisms.

## Features
- Real-time drowsiness detection using MediaPipe Face Mesh
- Eye Aspect Ratio (EAR) based fatigue analysis
- Android application developed in Kotlin
- Bluetooth communication using HC-05 module
- Instant buzzer warning system
- Automatic motor cut-off for safety
- Manual driver override and recovery mechanism
- Custom-built vehicle prototype for testing and validation

## Technologies Used
- Kotlin (Android)
- MediaPipe Face Mesh
- CameraX
- Arduino UNO
- HC-05 Bluetooth Module
- L298N Motor Driver
- DC Motor
- Bluetooth SPP Protocol

## Results
- Successfully detected driver drowsiness in real time
- Reliable Bluetooth communication between Android and Arduino
- Immediate alert generation upon fatigue detection
- Automatic vehicle stop mechanism worked consistently
- Demonstrated on a self-built miniature car model
