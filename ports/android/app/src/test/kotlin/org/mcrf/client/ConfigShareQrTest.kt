package org.mcrf.client

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import kotlin.random.Random

class ConfigShareQrTest {
    @Test fun aFittingLinkIsTheSingleQrPayload() {
        val link = link(800)
        val frames = checkNotNull(ConfigShareQr.prepare(link))
        assertEquals(1, frames.count)
        assertEquals(link, read(frames, 0))
        assertSame(ConfigShareQr.Scan.Ordinary, ConfigShareQr.Collector().accept(link))
    }

    @Test fun scannerRebuildsCanonicalLinkOnceFromDistinctPartsInAnyOrder() {
        val link = link(2500)
        val frames = checkNotNull(ConfigShareQr.prepare(link))
        assertEquals(3, frames.count)
        val values = List(frames.count) { read(frames, it) }
        val collector = ConfigShareQr.Collector()

        assertEquals(ConfigShareQr.Scan.Progress(1, 3, 1), collector.accept(values[2]))
        assertEquals(ConfigShareQr.Scan.Progress(1, 3, 1), collector.accept(values[2]))
        assertEquals(ConfigShareQr.Scan.Progress(2, 3, 2), collector.accept(values[0]))
        val complete = collector.accept(values[1]) as ConfigShareQr.Scan.Complete
        assertEquals(link, complete.link)
        assertNull(collector.progress)
    }

    @Test fun reconstructedKeyIsAcceptedByTheConfigurationLinkCodec() {
        val source = Base64.getUrlEncoder().encodeToString(Random(19).nextBytes(3_200))
        val link = ConfigShare.encode(JSONObject().put("synthetic", source))
        val frames = checkNotNull(ConfigShareQr.prepare(link))
        assertTrue(frames.count > 1)
        val collector = ConfigShareQr.Collector()
        repeat(frames.count - 1) { collector.accept(read(frames, it)) }

        val result = collector.accept(read(frames, frames.count - 1)) as ConfigShareQr.Scan.Complete
        assertTrue(ConfigShare.isShareLink(result.link))
        assertEquals(source, ConfigShare.decode(result.link).getString("synthetic"))
    }

    @Test fun aDifferentQrOrConflictingPartPreservesCurrentTransferUntilReset() {
        val first = read(checkNotNull(ConfigShareQr.prepare(link(2500))), 0)
        val other = read(checkNotNull(ConfigShareQr.prepare(link(2500, 'b'))), 0)
        val collector = ConfigShareQr.Collector()

        assertSame(ConfigShareQr.Scan.Ordinary, collector.accept("wg://synthetic"))
        assertEquals(ConfigShareQr.Scan.Progress(1, 3, 2), collector.accept(first))
        assertSame(ConfigShareQr.Scan.Mismatch, collector.accept(other))
        assertSame(ConfigShareQr.Scan.Mismatch, collector.accept(first.dropLast(1) + "b"))
        assertSame(ConfigShareQr.Scan.Mismatch, collector.accept("wg://synthetic"))
        assertEquals(ConfigShareQr.Scan.Progress(1, 3, 2), collector.progress)

        collector.reset()
        assertSame(ConfigShareQr.Scan.Ordinary, collector.accept("wg://synthetic"))
        assertEquals(ConfigShareQr.Scan.Progress(1, 3, 2), collector.accept(other))
    }

    @Test fun malformedFramesAndOversizeLinksAreBounded() {
        val maximum = checkNotNull(ConfigShareQr.prepare(link(16000)))
        assertEquals(16, maximum.count)
        val twoDigitFrame = read(maximum, 15)
        val collector = ConfigShareQr.Collector()

        assertNull(ConfigShareQr.prepare(link(16004)))
        assertNull(ConfigShareQr.prepare("mcrf://share?key=a%20b"))
        assertSame(ConfigShareQr.Scan.Invalid, collector.accept(twoDigitFrame.replace(":16:16:", ":16:17:")))
        assertSame(ConfigShareQr.Scan.Invalid, collector.accept(twoDigitFrame.replace(":16:16:", ":17:16:")))
        assertSame(ConfigShareQr.Scan.Invalid, collector.accept(twoDigitFrame.replace(":16:16:", ":01:16:")))
        assertSame(ConfigShareQr.Scan.Invalid, collector.accept(twoDigitFrame.replace("mcrf-qr:1:", "mcrf-qr:2:")))
        assertSame(ConfigShareQr.Scan.Invalid, collector.accept(twoDigitFrame.dropLast(1) + "="))
        assertSame(ConfigShareQr.Scan.Invalid, collector.accept(twoDigitFrame + "a"))
        assertNull(collector.progress)
        assertEquals(ConfigShareQr.Scan.Progress(1, 16, 1), collector.accept(twoDigitFrame))
    }

    @Test fun modifiedAssemblyFailsChecksumAndCanBeScannedAgain() {
        val link = link(2500)
        val frames = checkNotNull(ConfigShareQr.prepare(link))
        val values = List(frames.count) { read(frames, it) }
        val collector = ConfigShareQr.Collector()

        collector.accept(values[0])
        collector.accept(values[1])
        assertSame(ConfigShareQr.Scan.Corrupt, collector.accept(values[2].dropLast(1) + "b"))
        assertNull(collector.progress)

        collector.accept(values[0])
        collector.accept(values[1])
        assertEquals(link, (collector.accept(values[2]) as ConfigShareQr.Scan.Complete).link)
    }

    private fun link(length: Int, fill: Char = 'a') = "mcrf://share?key=" + fill.toString().repeat(length)

    private fun read(frames: ConfigShareQr.Frames, index: Int): String {
        val matrix = frames.matrix(index)
        val side = ConfigShareQr.SIZE
        val bytes = ByteArray(side * side) { if (matrix[it % side, it / side]) 0 else -1 }
        return checkNotNull(QrCodec.decode(side, side, bytes))
    }
}
