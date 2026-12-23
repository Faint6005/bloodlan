package dev.bloodlan

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Plain-LAN voice call engine matching Blood's "LVO1" UDP protocol:
 * 4 bytes ASCII "LVO1" + 4 bytes LE uint32 seq + 640 bytes 16 kHz mono PCM16 (20 ms).
 */
class VoiceCallEngine(
    private val localPort: Int,
    private val peerIp: String,
    private val peerPort: Int,
) {
    private val running = AtomicBoolean(false)
    private var socket: DatagramSocket? = null
    private var txThread: Thread? = null
    private var rxThread: Thread? = null

    companion object {
        const val SAMPLE_RATE = 16000
        const val FRAME_BYTES = 640
        const val HEADER_BYTES = 8
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (!running.compareAndSet(false, true)) return
        val sock = DatagramSocket(localPort)
        socket = sock
        val targetAddr = InetAddress.getByName(peerIp)

        txThread = Thread {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(FRAME_BYTES * 4)
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf,
            )
            val pcm = ByteArray(FRAME_BYTES)
            val pktBuf = ByteArray(HEADER_BYTES + FRAME_BYTES)
            var seq = 0
            try {
                recorder.startRecording()
                while (running.get()) {
                    val read = recorder.read(pcm, 0, FRAME_BYTES)
                    if (read > 0) {
                        pktBuf[0] = 'L'.code.toByte()
                        pktBuf[1] = 'V'.code.toByte()
                        pktBuf[2] = 'O'.code.toByte()
                        pktBuf[3] = '1'.code.toByte()
                        ByteBuffer.wrap(pktBuf, 4, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(seq++)
                        System.arraycopy(pcm, 0, pktBuf, HEADER_BYTES, read)
                        val pkt = DatagramPacket(pktBuf, HEADER_BYTES + read, targetAddr, peerPort)
                        sock.send(pkt)
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    recorder.stop()
                } catch (_: Exception) {
                }
                recorder.release()
            }
        }.apply {
            isDaemon = true
            start()
        }

        rxThread = Thread {
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(FRAME_BYTES * 4)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf)
                .build()
            val rxBuf = ByteArray(1500)
            try {
                track.play()
                while (running.get()) {
                    val pkt = DatagramPacket(rxBuf, rxBuf.size)
                    sock.receive(pkt)
                    if (pkt.length > HEADER_BYTES &&
                        rxBuf[0] == 'L'.code.toByte() &&
                        rxBuf[1] == 'V'.code.toByte() &&
                        rxBuf[2] == 'O'.code.toByte() &&
                        rxBuf[3] == '1'.code.toByte()
                    ) {
                        track.write(rxBuf, HEADER_BYTES, pkt.length - HEADER_BYTES)
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    track.stop()
                } catch (_: Exception) {
                }
                track.release()
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        socket?.close()
        socket = null
    }
}
