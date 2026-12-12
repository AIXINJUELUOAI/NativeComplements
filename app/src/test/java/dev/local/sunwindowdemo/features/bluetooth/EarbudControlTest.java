package dev.local.sunwindowdemo.features.bluetooth;

import dev.local.sunwindowdemo.features.bluetooth.VivoEarbuds.Effect;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.HexFormat;

import static dev.local.sunwindowdemo.features.bluetooth.EarbudModel.OPPO_AIR4_PRO;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class EarbudControlTest {
    @Test
    public void liveReaderSeparatesNotificationsFromRepliesAndStopsOnDisconnect() throws Exception {
        var input = new java.io.PipedInputStream();
        var peer = new java.io.PipedOutputStream(input);
        var sent = new ByteArrayOutputStream();
        var events = new java.util.concurrent.LinkedBlockingQueue<EarbudControl.Exchange.Frame>();
        var disconnected = new java.util.concurrent.CountDownLatch(1);
        var exchange = new EarbudControl.Exchange(input, sent);
        exchange.listen(events::add, failure -> disconnected.countDown());
        try {
            peer.write(bytes("aa0b00000402ff040003010104")); peer.flush();
            var notification = events.poll(2, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(0x0204, notification.command());
            assertArrayEquals(bytes("03010104"), notification.payload());
            var answer = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try { return exchange.readMode(OPPO_AIR4_PRO); }
                catch (java.io.IOException e) { throw new java.util.concurrent.CompletionException(e); }
            });
            peer.write(bytes("aa0b00000c8101040000010110")); peer.flush();
            assertEquals(EarbudControl.Strength.DEEP, answer.get(2, java.util.concurrent.TimeUnit.SECONDS).strength());
            peer.write(bytes("aa0b00000402ff040003010110")); peer.flush();
            assertArrayEquals(bytes("03010110"), events.poll(2, java.util.concurrent.TimeUnit.SECONDS).payload());
        } finally { peer.close(); }
        assertTrue(disconnected.await(2, java.util.concurrent.TimeUnit.SECONDS));
        input.close();
    }

    @Test
    public void validatesEarbudControlByReportedProduct() {
        assertTrue(EarbudControl.hasProduct(bytes("00107c06"), OPPO_AIR4_PRO));
        assertFalse(EarbudControl.hasProduct(bytes("00108c06"), OPPO_AIR4_PRO));
        assertFalse(EarbudControl.hasProduct(bytes("01107c06"), OPPO_AIR4_PRO));
        assertFalse(EarbudControl.hasProduct(bytes("00107c"), OPPO_AIR4_PRO));
    }

    @Test
    public void doesNotInventBatteryForAnAbsentOrUnknownPart() {
        var charge = EarbudControl.decodeBattery(bytes("000301de027f0300"));
        assertEquals(new BluetoothPanel.Charge(94, true), charge.left());
        assertNull(charge.right());
        assertNull(charge.box());
        var both = EarbudControl.decodeBattery(bytes("000203500237"));
        assertEquals(new BluetoothPanel.Charge(80, false), both.box());
        assertEquals(new BluetoothPanel.Charge(55, false), both.right());
        assertNull(both.left());
        assertNull(EarbudControl.decodeBattery(bytes("000101")));
    }

    @Test
    public void air4ProAcceptsLiveBasicAndExtendedModeReadbacks() {
        assertEquals(EarbudControl.Mode.OFF, EarbudControl.decodeMode(bytes("00010101"), OPPO_AIR4_PRO).mode());
        assertEquals(EarbudControl.Mode.TRANSPARENCY, EarbudControl.decodeMode(bytes("00010104"), OPPO_AIR4_PRO).mode());
        assertEquals(EarbudControl.Strength.DEEP, EarbudControl.decodeMode(bytes("00010110"), OPPO_AIR4_PRO).strength());
        assertNull(EarbudControl.decodeMode(bytes("00010103"), OPPO_AIR4_PRO));
    }

    @Test
    public void separatesReportedAndRequestedModesAndRejectsEchoes() {
        assertEquals(EarbudControl.Mode.OFF, EarbudControl.decodeMode(bytes("00010108"), OPPO_AIR4_PRO).mode());
        assertEquals(EarbudControl.Mode.TRANSPARENCY, EarbudControl.decodeMode(bytes("0001010001"), OPPO_AIR4_PRO).mode());
        assertEquals(EarbudControl.Mode.ANC, EarbudControl.decodeMode(bytes("00010120"), OPPO_AIR4_PRO).mode());
        assertNull(EarbudControl.decodeMode(bytes("00020108"), OPPO_AIR4_PRO));
        assertNull(EarbudControl.decodeMode(bytes("0001010008"), OPPO_AIR4_PRO));
        assertArrayEquals(new int[]{1, 1, 4}, EarbudControl.oppoSetPayload(OPPO_AIR4_PRO, new EarbudControl.NoiseSetting(EarbudControl.Mode.TRANSPARENCY)));
    }

    @Test
    public void ignoresUnrelatedFramesBeforeReadingTheMatchingReply() throws Exception {
        var input = new ByteArrayInputStream(bytes("aa0b00000402ff040003010108"
                + "aa0b00000c8102040000010140"
                + "aa0b00000c8101040000010108"));
        var sent = new ByteArrayOutputStream();
        var exchange = new EarbudControl.Exchange(input, sent);
        assertEquals(EarbudControl.Mode.OFF, exchange.readMode(OPPO_AIR4_PRO).mode());
        assertArrayEquals(bytes("aa0900000c010102000101"), sent.toByteArray());
    }

    @Test
    public void batteryUsesTheBatterySequenceWithoutConsumingTheModeSequence() throws Exception {
        var input = new ByteArrayInputStream(bytes("aa0b00000681f0040000010132"
                + "aa0b00000c8101040000010108"));
        var sent = new ByteArrayOutputStream();
        var exchange = new EarbudControl.Exchange(input, sent);
        assertEquals(new BluetoothPanel.Charge(50, false), EarbudControl.decodeBattery(exchange.query(0x0106)).left());
        assertEquals(EarbudControl.Mode.OFF, exchange.readMode(OPPO_AIR4_PRO).mode());
        assertArrayEquals(bytes("aa0700000601f00000aa0900000c010102000101"), sent.toByteArray());
    }

    @Test
    public void answersTheBudsClockRequestBeforeConsumingTheModeReply() throws Exception {
        var input = new ByteArrayInputStream(bytes("aa0700000005190000"
                + "aa0b00000c8101040000010108"));
        var sent = new ByteArrayOutputStream();
        assertEquals(EarbudControl.Mode.OFF, new EarbudControl.Exchange(input, sent).readMode(OPPO_AIR4_PRO).mode());
        assertEquals(25, sent.size());
        assertArrayEquals(bytes("aa0900000c010102000101aa0c0000008519050000"),
                Arrays.copyOf(sent.toByteArray(), 21));
    }

    @Test
    public void matchesOnlyTheSupportedFamiliesAndChecksTheOppoProduct() {
        assertEquals(EarbudModel.OPPO_FREE4_DYNAUDIO, EarbudModel.fromName("OPPO Enco Free4（丹拿版）"));
        assertEquals(EarbudModel.OPPO_BUDS3_PRO_PLUS, EarbudModel.fromName("OPPO Enco Buds3 Pro+"));
        assertEquals(EarbudModel.VIVO_AIR3_PRO, EarbudModel.fromName("vivo TWS Air 3 Pro"));
        assertEquals(EarbudModel.SYSTEM_TWS, EarbudModel.fromName("REDMI Buds 6 Lite"));
        assertEquals(EarbudModel.SYSTEM_TWS, EarbudModel.fromName("Pixel Buds Pro 2"));
        assertEquals(EarbudModel.UNKNOWN, EarbudModel.fromName("OnePlus Buds 4"));
        assertFalse(EarbudModel.SYSTEM_TWS.hasVendorBattery());
        assertFalse(EarbudModel.SYSTEM_TWS.supports(EarbudControl.Mode.ANC));
        assertTrue(EarbudControl.hasProduct(bytes("00108c06"), EarbudModel.OPPO_FREE4));
        assertFalse(EarbudControl.hasProduct(bytes("00107c06"), EarbudModel.OPPO_FREE4));
    }

    @Test
    public void decodesLegacyOppoModesAndWritesAdaptiveAsTwoBytes() {
        assertEquals(EarbudControl.Mode.ANC, EarbudControl.decodeMode(bytes("00010101"), EarbudModel.OPPO_AIR4).mode());
        assertEquals(EarbudControl.Mode.OFF, EarbudControl.decodeMode(bytes("00010102"), EarbudModel.OPPO_AIR4).mode());
        assertArrayEquals(new int[]{1, 1, 2}, EarbudControl.oppoSetPayload(EarbudModel.OPPO_AIR4, new EarbudControl.NoiseSetting(EarbudControl.Mode.OFF)));
        assertArrayEquals(new int[]{1, 1, 0, 8}, EarbudControl.oppoSetPayload(EarbudModel.OPPO_FREE4, new EarbudControl.NoiseSetting(EarbudControl.Mode.ADAPTIVE)));
        assertEquals(EarbudControl.Mode.ADAPTIVE, EarbudControl.decodeMode(bytes("0001010008"), EarbudModel.OPPO_FREE4).mode());
    }

    @Test
    public void onlyStandardTws5GetsPresetControls() {
        var model = EarbudModel.fromName("vivo TWS 5");
        assertEquals(EarbudModel.VIVO_TWS_5, model);
        assertFalse(model.supports(EarbudControl.Mode.ADAPTIVE));
        assertFalse(model.supportsSetting(new EarbudControl.NoiseSetting(EarbudControl.Mode.OFF, null, Effect.AUTO)));
        for (String name : new String[]{"vivo TWS 5 Pro", "vivo TWS 5 Hi-Fi", "vivo TWS 4"}) {
            var other = EarbudModel.fromName(name);
            assertTrue(other.supports(EarbudControl.Mode.ADAPTIVE));
            assertFalse(other.supportsSetting(Effect.AUTO.setting()));
            assertNull(VivoEarbuds.modePayload(bytes("00000301"), other, Effect.AUTO.setting()));
            assertNull(VivoEarbuds.decodeSetting(bytes("00000301"), other).effect());
        }
    }

    @Test
    public void tws5PresetsRoundTripWithoutChangingTheOtherMode() {
        var model = EarbudModel.VIVO_TWS_5;
        var effects = new Effect[]{Effect.AUTO, Effect.LIGHT, Effect.NORMAL, Effect.DEEP,
                Effect.PLANE, Effect.METRO, Effect.BUS, Effect.STANDARD, Effect.VOICE};
        var frames = new String[]{"000302", "000102", "000002", "000202", "000502",
                "000602", "000702", "020701", "020702"};
        for (int i = 0; i < effects.length; i++) {
            var desired = effects[i].setting();
            assertArrayEquals(bytes(frames[i]), VivoEarbuds.modePayload(bytes("00010702"), model, desired));
            assertEquals(desired, VivoEarbuds.decodeSetting(bytes("00" + frames[i]), model));
        }
        assertArrayEquals(bytes("010702"), VivoEarbuds.modePayload(bytes("00000702"), model,
                new EarbudControl.NoiseSetting(EarbudControl.Mode.OFF)));
        assertNull(VivoEarbuds.decodeSetting(bytes("00007f01"), model).effect());
        assertNull(VivoEarbuds.modePayload(bytes("0000030100000000"), model, Effect.AUTO.setting()));
    }

    @Test
    public void tws5RequiresTheRequestedEffectInReadbackEvenWhenAncIsAlreadyOn() throws Exception {
        var input = new ByteArrayInputStream(bytes("ff030004000a830000030301"
                + "ff030004001b823000000301"
                + "ff030004001b813000000101"
                + "ff030004001b823000000301"));
        var sent = new ByteArrayOutputStream();
        var result = VivoEarbuds.run(input, sent, EarbudModel.VIVO_TWS_5,
                Effect.LIGHT.setting(), true, false, () -> true);
        assertEquals(EarbudControl.UNCONFIRMED, result.error());
        assertEquals(Effect.AUTO.setting(), result.snapshot().noise());
        assertArrayEquals(bytes("ff040000000a0300ff040001001b023000ff040003001b0130000101"
                + "ff040001001b023000"), sent.toByteArray());
    }

    @Test
    public void vivoTws5WritesWholeFramesAndReadsBackTheChange() throws Exception {
        var input = new ByteArrayInputStream(bytes("ff030004000a830000030301"
                + "ff030004001b823000000301"
                + "ff030004001b813000020301"
                + "ff030004001b823000020301"));
        var frames = new java.util.ArrayList<String>();
        var sent = new ByteArrayOutputStream() {
            @Override public void write(byte[] data, int offset, int length) {
                frames.add(HexFormat.of().formatHex(data, offset, offset + length));
            }
        };
        var result = VivoEarbuds.run(input, sent, EarbudModel.VIVO_TWS_5,
                new EarbudControl.NoiseSetting(EarbudControl.Mode.TRANSPARENCY), true, false, () -> true);
        assertEquals(java.util.List.of("ff040000000a0300", "ff040001001b023000",
                "ff040003001b0130020301", "ff040001001b023000"), frames);
        assertEquals("", result.error());
        assertEquals(EarbudControl.Mode.TRANSPARENCY, result.snapshot().noise().mode());
    }

    @Test
    public void vivoReadsBatteryPartsAndPreservesOtherSettingsWhenChangingModes() throws Exception {
        var input = new ByteArrayInputStream(bytes("ff040002000a83000004"
                + "ff040004001b823000000301"
                + "ff040001001b813000"
                + "ff040004001b823000020301"
                + "ff040005001b82070040506606"));
        var sent = new ByteArrayOutputStream();
        var result = VivoEarbuds.run(input, sent, EarbudModel.VIVO_TWS_4,
                new EarbudControl.NoiseSetting(EarbudControl.Mode.TRANSPARENCY), true, true, () -> true);
        assertEquals(EarbudControl.Mode.TRANSPARENCY, result.snapshot().noise().mode());
        assertEquals(new BluetoothPanel.Charge(64, false), result.snapshot().battery().left());
        assertEquals(new BluetoothPanel.Charge(80, true), result.snapshot().battery().right());
        assertNull(result.snapshot().battery().box());
        assertEquals("", result.error());
        assertArrayEquals(bytes("ff040000000a0300ff040001001b023000ff040003001b0130020301"
                + "ff040001001b023000ff040000001b0207"), sent.toByteArray());
        assertNull(VivoEarbuds.modePayload(bytes("00010301"), EarbudModel.VIVO_TWS_3E,
                new EarbudControl.NoiseSetting(EarbudControl.Mode.ANC)));
    }

    @Test
    public void confirmsTheRequestedStrengthAndKeepsAdaptiveSeparate() {
        var medium = new EarbudControl.NoiseSetting(EarbudControl.Mode.ANC, EarbudControl.Strength.MEDIUM);
        assertEquals(medium, EarbudControl.decodeMode(bytes("00010120"), OPPO_AIR4_PRO));
        assertArrayEquals(new int[]{1, 1, 0x20}, EarbudControl.oppoSetPayload(OPPO_AIR4_PRO, medium));
        assertFalse(medium.matches(EarbudControl.decodeMode(bytes("00010110"), OPPO_AIR4_PRO)));
        assertTrue(medium.matches(EarbudControl.decodeMode(bytes("00010120"), OPPO_AIR4_PRO)));
        assertFalse(EarbudModel.OPPO_AIR5S.supportsSetting(medium));
        assertFalse(EarbudModel.VIVO_TWS_4.supportsSetting(medium));
        assertEquals(EarbudControl.Mode.ADAPTIVE,
                EarbudControl.decodeMode(bytes("0001010008"), EarbudModel.OPPO_FREE4).mode());
    }

    private static byte[] bytes(String hex) {
        return HexFormat.of().parseHex(hex);
    }
}
