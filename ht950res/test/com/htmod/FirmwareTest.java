package com.htmod;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Mise a jour du firmware (GAIA VM Upgrade) contre un poste simule : envoi par blocs avec saut,
 * attente de validation, redemarrage, validation, reprise apres coupure, erreur de variante, annulation, test.
 */
final class FirmwareTest {
    private FirmwareTest() {}

    static void run() throws Exception {
        System.out.println("Mise à jour du firmware :");

        byte[] file = container("ZARKOV77", 3, 25_000, 7);
        FirmwareUpdate.Image im = new FirmwareUpdate.Image("test.bin", file);
        WinTest.check("conteneur APPUHDR2 lu : variante " + im.variant + ", " + im.partitions + " partitions",
                "ZARKOV77".equals(im.variant) && im.partitions == 3);
        boolean refused = false;
        try { new FirmwareUpdate.Image("x", Arrays.copyOf(file, file.length - 10)); } catch (java.io.IOException e) { refused = true; }
        WinTest.check("fichier tronqué refusé", refused);
        File real = new File("E:\\firmware\\RT660_VR-N76_0.9.3-7_v147.bin");
        if (real.isFile()) {
            FirmwareUpdate.Image r = FirmwareUpdate.Image.load(real);
            WinTest.check("firmware RT-660 v147 : variante " + r.variant + ", " + r.partitions + " partition(s)",
                    "ZARKOV77".equals(r.variant) && r.partitions >= 1);
        }

        // --- mise a jour complete : saut de 10 octets au debut, blocs de 4000, validation differee, redemarrage, commit
        Sim s = new Sim(im, 4000, 10);
        FirmwareUpdate fw = s.engine();
        fw.start();
        s.pump(fw, 20_000);
        WinTest.check("mise à jour complète : " + s.finish + " (" + s.dataPackets + " paquets DATA, max " + s.maxData + " octets)",
                s.ok == Boolean.TRUE && s.rebooted && s.committed && s.validationWaits == 1
                        && Arrays.equals(Arrays.copyOfRange(file, 10, file.length), s.received.toByteArray()) && s.maxData <= 250);
        fw.close();

        // --- coupure en plein envoi : reprise au bon endroit apres reconnexion
        Sim c = new Sim(im, 1000, 0);
        c.cutAfter = 30;
        FirmwareUpdate fc = c.engine();
        fc.start();
        c.pump(fc, 20_000);
        WinTest.check("coupure pendant l'envoi puis reprise : " + c.finish,
                c.ok == Boolean.TRUE && c.cuts == 1 && Arrays.equals(file, c.received.toByteArray()));
        fc.close();

        // --- le poste refuse la variante
        Sim v = new Sim(im, 1000, 0);
        v.errorAtStart = 0x13;
        FirmwareUpdate fv = v.engine();
        fv.start();
        v.pump(fv, 5_000);
        WinTest.check("variante refusée : " + v.finish, v.ok == Boolean.FALSE && v.finish.contains("autre modèle") && v.errorAcked);
        fv.close();

        // --- refus du nouveau firmware au moment de la validation
        Sim n = new Sim(im, 4000, 0);
        n.keep = false;
        FirmwareUpdate fn = n.engine();
        fn.start();
        n.pump(fn, 20_000);
        WinTest.check("nouveau firmware refusé : COMMIT_CFM [1] (" + n.finish + ")", n.ok == Boolean.FALSE && n.commitAnswer == 1);
        fn.close();

        // --- annulation pendant l'envoi
        Sim a = new Sim(im, 1000, 0);
        a.abortAfter = 5;
        FirmwareUpdate fa = a.engine();
        fa.start();
        a.pump(fa, 5_000);
        WinTest.check("annulation : " + a.finish, a.ok == Boolean.FALSE && a.aborted);
        fa.close();

        // --- test de liaison : ouverture puis fermeture, aucun paquet de mise a jour
        Sim t = new Sim(im, 1000, 0);
        FirmwareUpdate ft = t.engine();
        ft.probe();
        t.pump(ft, 5_000);
        WinTest.check("test de liaison sans écriture : " + t.finish, t.ok == Boolean.TRUE && t.controls == 0 && t.disconnects == 1);
        ft.close();
    }

    /** Conteneur APPUHDR2 synthetique : en-tete (variante), n partitions aleatoires, pied de signature. */
    static byte[] container(String variant, int parts, int partSize, long seed) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] hdr = new byte[30];
        System.arraycopy(variant.getBytes(StandardCharsets.US_ASCII), 0, hdr, 0, 8);
        section(o, "APPUHDR2", hdr);
        Random r = new Random(seed);
        for (int i = 0; i < parts; i++) {
            byte[] b = new byte[partSize + i * 333];
            r.nextBytes(b);
            b[0] = 0;
            b[1] = (byte) i;
            section(o, "PARTDATA", b);
        }
        byte[] sig = new byte[0x80];
        r.nextBytes(sig);
        section(o, "APPUPFTR", sig);
        return o.toByteArray();
    }

    private static void section(ByteArrayOutputStream o, String tag, byte[] body) {
        o.writeBytes(tag.getBytes(StandardCharsets.US_ASCII));
        o.write(body.length >>> 24);
        o.write(body.length >>> 16);
        o.write(body.length >>> 8);
        o.write(body.length);
        o.writeBytes(body);
    }

    /** Poste simule (cote appareil de la bibliotheque Qualcomm VM Upgrade). */
    static final class Sim {
        final FirmwareUpdate.Image im;
        final int block, firstSkip;
        final LinkedBlockingQueue<Object[]> toHost = new LinkedBlockingQueue<>(); // {cmd, payload} ou {"lost"} / {"up"}
        final ByteArrayOutputStream received = new ByteArrayOutputStream();
        int resume = FirmwareUpdate.RESUME_DATA_TRANSFER, devPos, requested, dataPackets, maxData, validationWaits, controls,
                disconnects, cuts, cutAfter = -1, abortAfter = -1, errorAtStart = -1, commitAnswer = -1;
        boolean rebooted, committed, aborted, errorAcked, keep = true, validationAsked;
        Boolean ok;
        String finish = "";
        FirmwareUpdate engine;

        Sim(FirmwareUpdate.Image im, int block, int firstSkip) {
            this.im = im;
            this.block = block;
            this.firstSkip = firstSkip;
        }

        FirmwareUpdate engine() {
            engine = new FirmwareUpdate(im, this::fromHost, new FirmwareUpdate.Listener() {
                @Override public void onStep(String text) {}
                @Override public void onProgress(double percent) {}
                @Override public void onLog(String text) {}
                @Override public void onAskCommit() { toHost.add(new Object[]{"commit"}); }
                @Override public void onFinished(boolean o, String message) { ok = o; finish = message; }
            }, 3_000);
            return engine;
        }

        void pump(FirmwareUpdate fw, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            while (ok == null && System.currentTimeMillis() < end) {
                Object[] m = toHost.poll(50, TimeUnit.MILLISECONDS);
                if (m == null) continue;
                if ("lost".equals(m[0])) fw.onLinkLost();
                else if ("up".equals(m[0])) fw.onLinkUp();
                else if ("commit".equals(m[0])) fw.commit(keep);
                else if ("abortNow".equals(m[0])) fw.abort(); // clic sur ANNULER
                else fw.onGaia((Integer) m[0], (byte[]) m[1]);
            }
        }

        private void reply(int cmd, byte... p) { toHost.add(new Object[]{cmd, p}); }

        private void ack(int cmd, int status) { reply(cmd | FirmwareUpdate.ACK, (byte) status); }

        private void vmu(int op, byte... d) {
            byte[] p = new byte[4 + d.length];
            p[0] = FirmwareUpdate.EVENT_VMU_PACKET;
            p[1] = (byte) op;
            p[2] = (byte) (d.length >> 8);
            p[3] = (byte) d.length;
            System.arraycopy(d, 0, p, 4, d.length);
            reply(FirmwareUpdate.CMD_EVENT_NOTIFICATION, p);
        }

        private void bytesReq(int n, int skip) {
            requested = n;
            vmu(FirmwareUpdate.DATA_BYTES_REQ, cat(be(n), be(skip)));
        }

        private static byte[] be(int v) { return new byte[]{(byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v}; }

        private static byte[] cat(byte[] a, byte[] b) {
            byte[] r = Arrays.copyOf(a, a.length + b.length);
            System.arraycopy(b, 0, r, a.length, b.length);
            return r;
        }

        /** Commande recue de l'hote. */
        void fromHost(int vendor, int cmd, byte[] p) {
            if (vendor != FirmwareUpdate.VENDOR) return;
            switch (cmd) {
                case FirmwareUpdate.CMD_CONNECT: ack(cmd, 0); return;
                case FirmwareUpdate.CMD_DISCONNECT: disconnects++; ack(cmd, 0); return;
                case FirmwareUpdate.CMD_REGISTER_NOTIFICATION: ack(cmd, 0); return;
                case FirmwareUpdate.CMD_CONTROL: break;
                default: return;
            }
            controls++;
            int op = p[0] & 0xFF, len = ((p[1] & 0xFF) << 8) | (p[2] & 0xFF);
            byte[] d = Arrays.copyOfRange(p, 3, 3 + len);
            if (op == FirmwareUpdate.DATA) {
                // coupure simulee : le paquet est perdu, la liaison tombe puis revient
                if (cutAfter >= 0 && dataPackets == cutAfter) {
                    cutAfter = -1;
                    cuts++;
                    toHost.add(new Object[]{"lost"});
                    toHost.add(new Object[]{"up"});
                    return;
                }
                if (abortAfter >= 0 && dataPackets == abortAfter) { abortAfter = -1; toHost.add(new Object[]{"abortNow"}); }
            }
            ack(cmd, 0); // le poste accuse chaque VM_UPGRADE_CONTROL
            switch (op) {
                case FirmwareUpdate.SYNC_REQ:
                    if (!Arrays.equals(d, im.syncId())) throw new AssertionError("identifiant SYNC");
                    vmu(FirmwareUpdate.SYNC_CFM, new byte[]{(byte) resume, 0, 0, 0, 0, 0});
                    break;
                case FirmwareUpdate.START_REQ:
                    vmu(FirmwareUpdate.START_CFM, new byte[]{0, 0, 0});
                    break;
                case FirmwareUpdate.START_DATA_REQ:
                    if (errorAtStart >= 0) { vmu(FirmwareUpdate.ERROR_WARN_IND, (byte) (errorAtStart >> 8), (byte) errorAtStart); break; }
                    if (devPos == 0 && firstSkip > 0) { devPos = firstSkip; bytesReq(block, firstSkip); }
                    else bytesReq(Math.min(block, im.data.length - devPos), devPos); // reprise : saut jusqu'au bon octet
                    break;
                case FirmwareUpdate.DATA: {
                    dataPackets++;
                    int n = d.length - 1;
                    maxData = Math.max(maxData, n);
                    received.write(d, 1, n);
                    devPos += n;
                    requested -= n;
                    boolean last = d[0] == 1;
                    if (last != (devPos == im.data.length)) throw new AssertionError("drapeau dernier paquet");
                    if (!last && requested <= 0) bytesReq(Math.min(block, im.data.length - devPos), 0);
                    break;
                }
                case FirmwareUpdate.IS_VALIDATION_DONE_REQ:
                    if (!validationAsked) { validationAsked = true; validationWaits++; vmu(FirmwareUpdate.IS_VALIDATION_DONE_CFM, (byte) 0, (byte) 100); }
                    else { resume = FirmwareUpdate.RESUME_TRANSFER_COMPLETE; vmu(FirmwareUpdate.TRANSFER_COMPLETE_IND); }
                    break;
                case FirmwareUpdate.TRANSFER_COMPLETE_RES:
                    if (d.length == 1 && d[0] == 0) { // redemarrage sur la nouvelle image
                        rebooted = true;
                        resume = FirmwareUpdate.RESUME_IN_PROGRESS;
                        toHost.add(new Object[]{"lost"});
                        toHost.add(new Object[]{"up"});
                    }
                    break;
                case FirmwareUpdate.IN_PROGRESS_RES:
                    resume = FirmwareUpdate.RESUME_COMMIT;
                    vmu(FirmwareUpdate.COMMIT_REQ);
                    break;
                case FirmwareUpdate.COMMIT_CFM:
                    commitAnswer = d[0];
                    if (d[0] == 0) { committed = true; vmu(FirmwareUpdate.COMPLETE_IND); }
                    break;
                case FirmwareUpdate.ERROR_WARN_RES:
                    errorAcked = true;
                    break;
                case FirmwareUpdate.ABORT_REQ:
                    aborted = true;
                    vmu(FirmwareUpdate.ABORT_CFM);
                    break;
                default:
                    break;
            }
        }
    }
}
