/*
 * openScale
 * Copyright (C) 2026 olie.xdev <olie.xdeveloper@googlemail.com>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 */
package com.health.openscale.core.bluetooth.scales

import com.health.openscale.R
import com.health.openscale.core.bluetooth.data.ScaleMeasurement
import com.health.openscale.core.bluetooth.data.ScaleUser
import com.health.openscale.core.bluetooth.libs.SenheBodyCompositionLib
import com.health.openscale.core.service.ScannedDeviceInfo
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * HB Body Fat handler.
 *
 * The device uses the same FFF0/FFF1/FFF2 UUID trio as a few other scales, but the
 * wire format is different:
 * - notify on FFF1 with frames like: 5A <len> <ctx> <opcode> ... <xor> AA
 * - write on FFF2 with frames like:  A5 <len> <ctx> <opcode> ... <xor> AA
 *
 * Observed opcodes from the companion app:
 * - 0x33 / 0x44 / 0x17: startup handshake
 * - 0x10: poll current measurement; notifications carry weight
 * - 0x11: notifications carry raw impedance
 *
 * The scale publishes raw weight and impedance only. Body-composition values are derived
 * app-side from the Senhe/Vitafit model bundled by the companion app.
 */
class HBBodyFatHandler : ScaleDeviceHandler() {

    companion object {
        private val SERVICE = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        private val CHAR_NOTIFY = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        private val CHAR_WRITE = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")

        private const val START_APP = 0xA5
        private const val START_SCALE = 0x5A
        private const val FRAME_END = 0xAA
        private const val ACTIVE_CONTEXT = 0x26

        private const val OP_WEIGHT = 0x10
        private const val OP_IMPEDANCE = 0x11
        private const val OP_START_A = 0x33
        private const val OP_START_B = 0x44
        private const val OP_START_C = 0x17

        private const val MAX_POLLS_BEFORE_WEIGHT_ONLY = 30
    }

    private data class VendorFrame(
        val context: Int,
        val opcode: Int,
        val payload: ByteArray,
    )

    private var latestWeightKg: Float? = null
    private var latestImpedanceOhm: Int? = null
    private var measurementPublished = false
    private var weightFramesSeen = 0
    private var pollsSent = 0

    override fun supportFor(device: ScannedDeviceInfo): DeviceSupport? {
        val name = device.name.trim()
        if (!name.startsWith("HB Body Fat", ignoreCase = true)) return null

        val capabilities = setOf(
            DeviceCapability.LIVE_WEIGHT_STREAM,
            DeviceCapability.BODY_COMPOSITION
        )

        return DeviceSupport(
            displayName = "HB Body Fat",
            capabilities = capabilities,
            implemented = capabilities,
            linkMode = LinkMode.CONNECT_GATT
        )
    }

    override fun onConnected(user: ScaleUser) {
        latestWeightKg = null
        latestImpedanceOhm = null
        measurementPublished = false
        weightFramesSeen = 0
        pollsSent = 0

        setNotifyOn(SERVICE, CHAR_NOTIFY)

        // Match the observed companion-app sequence before polling for measurements.
        repeat(2) {
            sendCommand(OP_START_A, byteArrayOf(0x00), withResponse = true)
            sendCommand(OP_START_A, byteArrayOf(0x00), withResponse = true)
            sendCommand(OP_START_B, byteArrayOf(), withResponse = true)
            sendCommand(OP_START_C, byteArrayOf(0x01), withResponse = true)
        }

        queueMeasurementPoll()
        userInfo(R.string.bt_info_step_on_scale)
    }

    override fun onDisconnected() {
        latestWeightKg = null
        latestImpedanceOhm = null
        measurementPublished = false
        weightFramesSeen = 0
        pollsSent = 0
    }

    override fun onNotification(characteristic: UUID, data: ByteArray, user: ScaleUser) {
        if (characteristic != CHAR_NOTIFY || measurementPublished) return

        val frame = parseScaleFrame(data) ?: return

        when (frame.opcode) {
            OP_WEIGHT -> {
                handleWeightFrame(frame.payload)
                maybePublish(user)
                if (!measurementPublished) {
                    if (latestImpedanceOhm == null && weightFramesSeen >= MAX_POLLS_BEFORE_WEIGHT_ONLY) {
                        publishMeasurement(user, weightOnly = true)
                    } else {
                        queueMeasurementPoll()
                    }
                }
            }

            OP_IMPEDANCE -> {
                handleImpedanceFrame(frame.payload)
                maybePublish(user)
            }

            OP_START_A, OP_START_B, OP_START_C -> {
                logD(
                    "HB Body Fat ack opcode=0x${frame.opcode.toString(16).uppercase(Locale.US)} " +
                        "ctx=0x${frame.context.toString(16).uppercase(Locale.US)}"
                )
            }

            else -> {
                logD(
                    "HB Body Fat unhandled opcode=0x${frame.opcode.toString(16).uppercase(Locale.US)} " +
                        "ctx=0x${frame.context.toString(16).uppercase(Locale.US)}"
                )
            }
        }
    }

    private fun handleWeightFrame(payload: ByteArray) {
        if (payload.size < 6) {
            logW("HB Body Fat weight payload too short: ${payload.size}")
            return
        }

        val weightRaw = u16be(payload, payload.size - 2)
        val weightKg = weightRaw / 100.0f
        if (weightKg !in 5.0f..300.0f) {
            logW("HB Body Fat weight out of range: raw=$weightRaw")
            return
        }

        latestWeightKg = weightKg
        weightFramesSeen += 1
        userInfo(R.string.bluetooth_scale_info_measuring_weight, weightKg)
        logD("HB Body Fat weight frame: $weightKg kg")
    }

    private fun handleImpedanceFrame(payload: ByteArray) {
        if (payload.size < 2) {
            logW("HB Body Fat impedance payload too short: ${payload.size}")
            return
        }

        val impedance = u16be(payload, payload.size - 2)
        if (impedance !in SenheBodyCompositionLib.MIN_IMPEDANCE_OHM..SenheBodyCompositionLib.MAX_IMPEDANCE_OHM) {
            logW("HB Body Fat impedance out of range: $impedance")
            return
        }

        latestImpedanceOhm = impedance
        logD("HB Body Fat impedance frame: $impedance ohm")
    }

    private fun maybePublish(user: ScaleUser) {
        if (measurementPublished) return
        if (latestWeightKg == null || latestImpedanceOhm == null) return

        publishMeasurement(user, weightOnly = false)
    }

    private fun publishMeasurement(user: ScaleUser, weightOnly: Boolean) {
        val weight = latestWeightKg ?: return
        val impedance = latestImpedanceOhm

        val measurement = ScaleMeasurement().apply {
            userId = user.id
            dateTime = Date()
            this.weight = weight
        }

        if (!weightOnly &&
            impedance != null &&
            impedance in SenheBodyCompositionLib.MIN_IMPEDANCE_OHM..SenheBodyCompositionLib.MAX_IMPEDANCE_OHM
        ) {
            measurement.impedance = impedance.toDouble()

            val lib = SenheBodyCompositionLib(
                gender = user.gender,
                age = user.age,
                activityLevel = user.activityLevel,
                weightKg = weight,
                heightCm = user.bodyHeight,
                impedanceOhm = impedance.toFloat()
            )
            if (lib.isBodyCompositionSupported) {
                measurement.fat = lib.fatPercentage
                measurement.subcutaneousFat = lib.subcutaneousFatPercentage
                measurement.water = lib.waterPercentage
                measurement.muscle = lib.muscleMassPercentage
                measurement.skeletalMuscle = lib.skeletalMusclePercentage
                measurement.protein = lib.proteinPercentage
                measurement.visceralFat = lib.visceralFat
                measurement.bone = lib.boneMassKg
                measurement.lbm = lib.fatFreeMassKg
                measurement.desirableWeight = lib.desirableWeightKg
                measurement.bodyAge = lib.bodyAge
                measurement.bodyScore = lib.bodyScore
                measurement.bmr = lib.basalMetabolicRate
            }
        }

        measurementPublished = true
        publish(measurement)
        requestDisconnect()
    }

    private fun queueMeasurementPoll() {
        if (measurementPublished) return
        if (pollsSent >= MAX_POLLS_BEFORE_WEIGHT_ONLY && latestImpedanceOhm == null) return

        pollsSent += 1
        sendCommand(OP_WEIGHT, byteArrayOf(0x02), withResponse = false)
    }

    private fun sendCommand(opcode: Int, payload: ByteArray, withResponse: Boolean) {
        val packet = buildCommand(opcode, payload)
        writeTo(SERVICE, CHAR_WRITE, packet, withResponse = withResponse)
    }

    private fun buildCommand(opcode: Int, payload: ByteArray): ByteArray {
        val length = payload.size + 4
        val frame = ByteArray(length + 2)
        frame[0] = START_APP.toByte()
        frame[1] = length.toByte()
        frame[2] = ACTIVE_CONTEXT.toByte()
        frame[3] = opcode.toByte()
        if (payload.isNotEmpty()) {
            payload.copyInto(frame, destinationOffset = 4)
        }
        frame[frame.lastIndex - 1] = xorChecksum(frame, 1, frame.lastIndex - 2)
        frame[frame.lastIndex] = FRAME_END.toByte()
        return frame
    }

    private fun parseScaleFrame(data: ByteArray): VendorFrame? {
        if (data.size < 6) {
            logW("HB Body Fat frame too short: ${data.size}")
            return null
        }
        if ((data[0].toInt() and 0xFF) != START_SCALE || (data.last().toInt() and 0xFF) != FRAME_END) {
            logW("HB Body Fat invalid frame markers")
            return null
        }

        val declaredLength = data[1].toInt() and 0xFF
        if (declaredLength + 2 != data.size) {
            logW("HB Body Fat invalid frame length: declared=$declaredLength actual=${data.size}")
            return null
        }

        val expectedChecksum = data[data.lastIndex - 1]
        val actualChecksum = xorChecksum(data, 1, data.lastIndex - 2)
        if (expectedChecksum != actualChecksum) {
            logW("HB Body Fat checksum mismatch")
            return null
        }

        return VendorFrame(
            context = data[2].toInt() and 0xFF,
            opcode = data[3].toInt() and 0xFF,
            payload = data.copyOfRange(4, data.lastIndex - 1)
        )
    }

    private fun xorChecksum(data: ByteArray, from: Int, toInclusive: Int): Byte {
        var xor = 0
        for (idx in from..toInclusive) {
            xor = xor xor (data[idx].toInt() and 0xFF)
        }
        return xor.toByte()
    }

    private fun u16be(data: ByteArray, offset: Int): Int {
        return ((data[offset].toInt() and 0xFF) shl 8) or
            (data[offset + 1].toInt() and 0xFF)
    }
}
