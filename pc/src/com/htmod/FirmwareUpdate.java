/*
 * HTMOD : mise a jour du firmware du poste (Benshi / Vero / BTech / Radtel, puce Qualcomm CSR8670) par
 * le protocole Qualcomm GAIA « VM Upgrade », comme l'appli officielle (UpdateActivity / UpdateVMFragment
 * de com.benshikj.ht, bibliotheque Qualcomm GAIA Control) :
 *
 *   - commandes GAIA du vendeur Qualcomm 0x000A, sur la liaison de commandes deja ouverte avec le poste :
 *     0x0640 VM_UPGRADE_CONNECT, 0x0641 VM_UPGRADE_DISCONNECT, 0x0642 VM_UPGRADE_CONTROL (paquet VMU),
 *     0x4001 REGISTER_NOTIFICATION [0x12 = VMU_PACKET] ; le poste repond par la notification 0x4003 [0x12, paquet VMU] ;
 *   - paquet VMU : [opcode][longueur:2, gros-boutiste][donnees] ;
 *   - deroulement : CONNECT, SYNC_REQ (4 derniers octets du MD5 du fichier), START_REQ, puis selon le point
 *     de reprise renvoye par le poste : START_DATA_REQ, DATA_BYTES_REQ (nombre:4, decalage:4) <-> DATA
 *     ([dernier paquet ?][<= 250 octets]), IS_VALIDATION_DONE_REQ, TRANSFER_COMPLETE_IND/RES (le poste
 *     redemarre sur le nouveau firmware), reconnexion, IN_PROGRESS_RES, COMMIT_REQ/CFM, COMPLETE_IND.
 *
 * Le fichier est envoye tel quel (conteneur APPUHDR2 / PARTDATA / APPUPFTR de l'outil Qualcomm). Le poste
 * ecrit l'image dans sa seconde banque et la verifie avant de redemarrer ; tant que la validation (COMMIT)
 * n'a pas eu lieu, il revient a l'ancien firmware si le nouveau ne demarre pas ou si on refuse de valider.
 * Une coupure pendant le transfert n'est pas grave : a la reconnexion, le poste indique ou reprendre.
 */
package com.htmod;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

final class FirmwareUpdate {
    static final int VENDOR = 0x000A;
    static final int CMD_CONNECT = 0x0640, CMD_DISCONNECT = 0x0641, CMD_CONTROL = 0x0642;
    static final int CMD_REGISTER_NOTIFICATION = 0x4001, CMD_EVENT_NOTIFICATION = 0x4003, EVENT_VMU_PACKET = 0x12;
    static final int ACK = 0x8000;

    // opcodes des paquets VMU (bibliotheque Qualcomm VM Upgrade)
    static final int START_REQ = 0x01, START_CFM = 0x02, DATA_BYTES_REQ = 0x03, DATA = 0x04, ABORT_REQ = 0x07, ABORT_CFM = 0x08,
            TRANSFER_COMPLETE_IND = 0x0B, TRANSFER_COMPLETE_RES = 0x0C, IN_PROGRESS_RES = 0x0E, COMMIT_REQ = 0x0F,
            COMMIT_CFM = 0x10, ERROR_WARN_IND = 0x11, COMPLETE_IND = 0x12, SYNC_REQ = 0x13, SYNC_CFM = 0x14,
            START_DATA_REQ = 0x15, IS_VALIDATION_DONE_REQ = 0x16, IS_VALIDATION_DONE_CFM = 0x17,
            ERASE_SQIF_REQ = 0x1D, ERASE_SQIF_CFM = 0x1E, ERROR_WARN_RES = 0x1F;

    // points de reprise renvoyes par SYNC_CFM
    static final int RESUME_DATA_TRANSFER = 0, RESUME_VALIDATION = 1, RESUME_TRANSFER_COMPLETE = 2, RESUME_IN_PROGRESS = 3, RESUME_COMMIT = 4;

    static final int MAX_DATA = 250;            // octets de firmware par paquet DATA (comme l'appli officielle)
    static final int ERR_BATTERY_LOW = 0x21, ERR_SYNC_ID_DIFFERENT = 0x81;

    /** Envoi d'une commande GAIA sur la liaison du poste. */
    interface Port {
        void send(int vendor, int cmd, byte[] payload);
    }

    interface Listener {
        void onStep(String text);
        void onProgress(double percent);
        void onLog(String text);
        /** Le poste tourne sur le nouveau firmware et demande de le valider : repondre par commit(true/false). */
        void onAskCommit();
        void onFinished(boolean ok, String message);
    }

    enum State { IDLE, CONNECTING, SYNC, STARTING, TRANSFER, VALIDATION, REBOOTING, IN_PROGRESS, COMMIT, ABORTING, DONE, FAILED }

    // ------------------------------------------------------------------ Fichier

    /** Fichier de mise a jour Qualcomm (APPUHDR2). */
    static final class Image {
        final byte[] data;
        final byte[] md5;
        final String variant;   // ex. « ZARKOV77 » : le poste refuse une image prevue pour un autre modele
        final String name;
        final int partitions;

        Image(String name, byte[] data) throws IOException {
            if (data.length < 64 || !new String(data, 0, 8, StandardCharsets.US_ASCII).equals("APPUHDR2"))
                throw new IOException(Tr.t("ce n'est pas un firmware Qualcomm (en-tête APPUHDR2 absent)"));
            int hlen = ((data[8] & 0xFF) << 24) | ((data[9] & 0xFF) << 16) | ((data[10] & 0xFF) << 8) | (data[11] & 0xFF);
            if (hlen < 8 || 12 + hlen > data.length) throw new IOException(Tr.t("en-tête APPUHDR2 abîmé"));
            // sections [nom:8][longueur:4][donnees] : PARTDATA..., puis APPUPFTR (signature) en dernier
            int o = 12 + hlen, parts = 0;
            boolean footer = false;
            while (o + 12 <= data.length) {
                String tag = new String(data, o, 8, StandardCharsets.US_ASCII);
                long ln = ((data[o + 8] & 0xFFL) << 24) | ((data[o + 9] & 0xFF) << 16) | ((data[o + 10] & 0xFF) << 8) | (data[o + 11] & 0xFF);
                if (o + 12 + ln > data.length) break;
                if (tag.equals("PARTDATA")) parts++;
                o += 12 + (int) ln;
                if (tag.equals("APPUPFTR")) { footer = o == data.length; break; }
            }
            if (parts == 0 || !footer) throw new IOException(Tr.t("fichier incomplet ou abîmé (sections PARTDATA / APPUPFTR)"));
            this.partitions = parts;
            this.name = name;
            this.data = data;
            this.variant = new String(data, 12, 8, StandardCharsets.US_ASCII).replaceAll("[^\\x20-\\x7E]", "").trim();
            try {
                this.md5 = MessageDigest.getInstance("MD5").digest(data);
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IOException(e);
            }
        }

        static Image load(File f) throws IOException {
            return new Image(f.getName(), Files.readAllBytes(f.toPath()));
        }

        String md5Hex() {
            StringBuilder sb = new StringBuilder();
            for (byte b : md5) sb.append(String.format("%02x", b & 0xFF));
            return sb.toString();
        }

        /** Identifiant de la mise a jour pour SYNC_REQ : 4 derniers octets du MD5. */
        byte[] syncId() {
            return new byte[]{md5[12], md5[13], md5[14], md5[15]};
        }
    }

    // ------------------------------------------------------------------ Moteur

    private final Image image;
    private final Port port;
    private final Listener listener;
    private final ScheduledExecutorService timer;
    private final long timeoutMs;

    private State state = State.IDLE;
    private int resumePoint = RESUME_DATA_TRANSFER;
    private int offset;             // prochain octet du fichier a envoyer
    private int toSend;             // octets encore demandes par le dernier DATA_BYTES_REQ
    private boolean lastSent;       // le paquet DATA marque « dernier » est parti
    private boolean resyncAfterAbort;
    private int startRetries;
    private boolean linkUp = true;
    private boolean probing;        // simple test : ouverture puis fermeture, rien n'est ecrit dans le poste
    private ScheduledFuture<?> watchdog;
    private double lastPercent = -1;

    FirmwareUpdate(Image image, Port port, Listener listener) {
        this(image, port, listener, 30_000);
    }

    FirmwareUpdate(Image image, Port port, Listener listener, long timeoutMs) {
        this.image = image;
        this.port = port;
        this.listener = listener;
        this.timeoutMs = timeoutMs;
        this.timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "htmod-firmware");
            t.setDaemon(true);
            return t;
        });
    }

    synchronized State state() { return state; }

    synchronized boolean active() {
        return state != State.IDLE && state != State.DONE && state != State.FAILED;
    }

    Image image() { return image; }

    /** Lance (ou relance apres une erreur) la mise a jour. */
    synchronized void start() {
        probing = false;
        resumePoint = RESUME_DATA_TRANSFER;
        startRetries = 0;
        connect(Tr.t("Ouverture de la mise à jour…"));
    }

    /** Test sans risque : le poste accepte-t-il d'ouvrir une mise a jour sur cette liaison ? */
    synchronized void probe() {
        probing = true;
        connect(Tr.t("Test de la liaison de mise à jour…"));
    }

    /** Annulation : le poste efface l'image partielle et reste sur l'ancien firmware. */
    synchronized void abort() {
        if (!active()) return;
        if (state == State.CONNECTING || state == State.REBOOTING || !linkUp) {
            finish(false, Tr.t("Mise à jour annulée."));
            return;
        }
        resyncAfterAbort = false;
        state = State.ABORTING;
        step(Tr.t("Annulation…"));
        vmu(ABORT_REQ, null);
        arm(timeoutMs);
    }

    /** Reponse de l'utilisateur a onAskCommit : true = garder le nouveau firmware, false = revenir a l'ancien. */
    synchronized void commit(boolean keep) {
        if (state != State.COMMIT) return;
        log(keep ? Tr.t("Validation du nouveau firmware") : Tr.t("Nouveau firmware refusé : retour à l'ancien"));
        vmu(COMMIT_CFM, new byte[]{(byte) (keep ? 0 : 1)});
        if (!keep) {
            finish(false, Tr.t("Nouveau firmware refusé : le poste revient à l'ancien."));
            return;
        }
        step(Tr.t("Validation…"));
        arm(timeoutMs);
    }

    /** Liaison de commandes (re)ouverte et poste pret : reprise apres le redemarrage ou une coupure. */
    synchronized void onLinkUp() {
        linkUp = true;
        if (!active() || state == State.ABORTING || probing) return;
        if (state == State.REBOOTING) log(Tr.t("Poste reconnecté après redémarrage"));
        else log(Tr.t("Liaison rétablie : reprise de la mise à jour"));
        connect(Tr.t("Reprise de la mise à jour…"));
    }

    synchronized void onLinkLost() {
        linkUp = false;
        if (!active()) return;
        if (state == State.ABORTING) { finish(false, Tr.t("Mise à jour annulée.")); return; }
        if (state != State.REBOOTING) {
            log(Tr.t("Liaison perdue : la mise à jour reprendra à la reconnexion du poste"));
            step(Tr.t("Liaison perdue, en attente du poste…"));
        }
        arm(5 * 60_000); // le poste a 5 minutes pour revenir
    }

    /**
     * Reponse GAIA du vendeur 0x000A : cmd avec le bit 0x8000 = accuse de reception (payload[0] = etat).
     * Renvoie true si le paquet concernait la mise a jour.
     */
    synchronized boolean onGaia(int cmd, byte[] payload) {
        if (payload == null) payload = new byte[0];
        if ((cmd & ACK) != 0) {
            onAck(cmd & 0x7FFF, payload.length > 0 ? payload[0] & 0xFF : 0);
            return true;
        }
        if (cmd == CMD_EVENT_NOTIFICATION && payload.length >= 4 && (payload[0] & 0xFF) == EVENT_VMU_PACKET) {
            int op = payload[1] & 0xFF;
            int len = Math.min(((payload[2] & 0xFF) << 8) | (payload[3] & 0xFF), payload.length - 4);
            byte[] d = new byte[Math.max(len, 0)];
            System.arraycopy(payload, 4, d, 0, d.length);
            if (active()) onVmu(op, d);
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ Reception

    private void onAck(int cmd, int status) {
        if (!active()) return;
        switch (cmd) {
            case CMD_CONNECT:
                if (state != State.CONNECTING) return;
                if (status != 0) { fail(Tr.t("le poste refuse d'ouvrir la mise à jour (état ") + status + ")"); return; }
                if (probing) {
                    port.send(VENDOR, CMD_DISCONNECT, null);
                    finish(true, Tr.t("Le poste accepte la mise à jour par cette liaison (rien n'a été modifié)."));
                    return;
                }
                port.send(VENDOR, CMD_REGISTER_NOTIFICATION, new byte[]{EVENT_VMU_PACKET});
                sync();
                break;
            case CMD_REGISTER_NOTIFICATION:
                if (status != 0) log(Tr.t("Abonnement aux paquets de mise à jour refusé (état ") + status + ")");
                break;
            case CMD_CONTROL:
                if (status != 0) { fail(Tr.t("commande de mise à jour refusée par le poste (état ") + status + ")"); return; }
                if (state != State.TRANSFER) return;
                if (lastSent) {
                    state = State.VALIDATION;
                    step(Tr.t("Vérification de l'image par le poste…"));
                    vmu(IS_VALIDATION_DONE_REQ, null);
                    arm(timeoutMs);
                } else if (toSend > 0) {
                    sendData();
                }
                break;
            case CMD_DISCONNECT:
                break;
            default:
                break;
        }
    }

    private void onVmu(int op, byte[] d) {
        arm(state == State.REBOOTING ? 5 * 60_000 : timeoutMs);
        switch (op) {
            case SYNC_CFM:
                resumePoint = d.length > 0 ? d[0] & 0xFF : RESUME_DATA_TRANSFER;
                log(Tr.t("Point de reprise indiqué par le poste : ") + resumeName(resumePoint));
                state = State.STARTING;
                vmu(START_REQ, null);
                break;
            case START_CFM: {
                int st = d.length > 0 ? d[0] & 0xFF : -1;
                if (st == 9 && startRetries < 5) { // poste occupe : nouvel essai 2 s plus tard
                    startRetries++;
                    timer.schedule(() -> { synchronized (this) { if (state == State.STARTING) vmu(START_REQ, null); } }, 2, TimeUnit.SECONDS);
                    return;
                }
                if (st != 0) { fail(Tr.t("démarrage de la mise à jour refusé (état ") + st + ")"); return; }
                startRetries = 0;
                switch (resumePoint) {
                    case RESUME_COMMIT:
                        askCommit();
                        break;
                    case RESUME_TRANSFER_COMPLETE:
                        transferComplete();
                        break;
                    case RESUME_IN_PROGRESS:
                        state = State.IN_PROGRESS;
                        step(Tr.t("Nouveau firmware démarré, finalisation…"));
                        vmu(IN_PROGRESS_RES, new byte[]{0});
                        break;
                    case RESUME_VALIDATION:
                        state = State.VALIDATION;
                        step(Tr.t("Vérification de l'image par le poste…"));
                        vmu(IS_VALIDATION_DONE_REQ, null);
                        break;
                    default:
                        state = State.TRANSFER;
                        offset = 0;
                        toSend = 0;
                        lastSent = false;
                        step(Tr.t("Envoi du firmware…"));
                        vmu(START_DATA_REQ, null);
                }
                break;
            }
            case DATA_BYTES_REQ: {
                if (state != State.TRANSFER || d.length < 8) return;
                int n = be32(d, 0), skip = be32(d, 4);
                if (skip > 0 && offset + skip < image.data.length) offset += skip;
                toSend = Math.max(0, Math.min(n, image.data.length - offset));
                lastSent = false;
                sendData();
                break;
            }
            case IS_VALIDATION_DONE_CFM: {
                int wait = d.length >= 2 ? ((d[0] & 0xFF) << 8) | (d[1] & 0xFF) : 0;
                wait = Math.max(100, Math.min(wait, 10_000));
                timer.schedule(() -> { synchronized (this) { if (state == State.VALIDATION) vmu(IS_VALIDATION_DONE_REQ, null); } },
                        wait, TimeUnit.MILLISECONDS);
                break;
            }
            case TRANSFER_COMPLETE_IND:
                transferComplete();
                break;
            case COMMIT_REQ:
                askCommit();
                break;
            case ERASE_SQIF_REQ:
                log(Tr.t("Effacement de la mémoire de mise à jour demandé par le poste"));
                vmu(ERASE_SQIF_CFM, new byte[]{0});
                break;
            case COMPLETE_IND:
                port.send(VENDOR, CMD_DISCONNECT, null);
                finish(true, Tr.t("Mise à jour terminée : le poste tourne sur le nouveau firmware."));
                break;
            case ABORT_CFM:
                if (resyncAfterAbort) {
                    resyncAfterAbort = false;
                    sync();
                } else {
                    port.send(VENDOR, CMD_DISCONNECT, null);
                    finish(false, Tr.t("Mise à jour annulée : le poste garde son firmware."));
                }
                break;
            case ERROR_WARN_IND: {
                int code = d.length >= 2 ? ((d[0] & 0xFF) << 8) | (d[1] & 0xFF) : (d.length == 1 ? d[0] & 0xFF : -1);
                vmu(ERROR_WARN_RES, new byte[]{(byte) (code >> 8), (byte) code});
                if (code == ERR_SYNC_ID_DIFFERENT) {
                    // le poste garde une mise a jour inachevee d'un autre fichier : on l'abandonne et on recommence
                    log(Tr.t("Le poste avait commencé un autre firmware : abandon de celui-ci et nouveau départ"));
                    resyncAfterAbort = true;
                    state = State.ABORTING;
                    vmu(ABORT_REQ, null);
                } else if (code == ERR_BATTERY_LOW) {
                    fail(Tr.t("batterie du poste trop faible : chargez-le, puis relancez (la mise à jour reprendra où elle en était)"));
                } else {
                    fail(Tr.t("erreur signalée par le poste : ") + errorName(code));
                }
                break;
            }
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ Envoi

    private void connect(String text) {
        state = State.CONNECTING;
        step(text);
        port.send(VENDOR, CMD_CONNECT, null);
        arm(timeoutMs);
    }

    private void sync() {
        state = State.SYNC;
        step(Tr.t("Synchronisation avec le poste…"));
        vmu(SYNC_REQ, image.syncId());
    }

    private void sendData() {
        int n = Math.min(Math.min(toSend, MAX_DATA), image.data.length - offset);
        boolean last = offset + n >= image.data.length;
        byte[] p = new byte[n + 1];
        p[0] = (byte) (last ? 1 : 0);
        System.arraycopy(image.data, offset, p, 1, n);
        offset += n;
        toSend = last ? 0 : toSend - n;
        lastSent = last;
        vmu(DATA, p);
        double pct = offset * 100.0 / image.data.length;
        if (pct - lastPercent >= 0.25 || last) {
            lastPercent = pct;
            listener.onProgress(pct);
        }
    }

    private void transferComplete() {
        listener.onProgress(100);
        state = State.REBOOTING;
        step(Tr.t("Image vérifiée : le poste redémarre sur le nouveau firmware…"));
        vmu(TRANSFER_COMPLETE_RES, new byte[]{0});
        arm(5 * 60_000);
    }

    private void askCommit() {
        state = State.COMMIT;
        step(Tr.t("Le nouveau firmware fonctionne : à valider"));
        cancelWatchdog();
        listener.onAskCommit();
    }

    private void vmu(int op, byte[] data) {
        int n = data == null ? 0 : data.length;
        byte[] p = new byte[3 + n];
        p[0] = (byte) op;
        p[1] = (byte) (n >> 8);
        p[2] = (byte) n;
        if (n > 0) System.arraycopy(data, 0, p, 3, n);
        port.send(VENDOR, CMD_CONTROL, p);
    }

    // ------------------------------------------------------------------ Divers

    private void arm(long ms) {
        cancelWatchdog();
        watchdog = timer.schedule(() -> {
            synchronized (this) {
                if (!active() || state == State.COMMIT) return;
                fail(state == State.REBOOTING || !linkUp ? Tr.t("le poste n'est pas revenu (rallumez-le, reconnectez-le, puis relancez)")
                        : Tr.t("le poste ne répond plus"));
            }
        }, ms, TimeUnit.MILLISECONDS);
    }

    private void cancelWatchdog() {
        if (watchdog != null) watchdog.cancel(false);
        watchdog = null;
    }

    private void fail(String why) {
        if (linkUp) port.send(VENDOR, CMD_DISCONNECT, null);
        finish(false, Tr.t("Échec : ") + why + ".");
    }

    private void finish(boolean ok, String msg) {
        cancelWatchdog();
        state = ok ? State.DONE : State.FAILED;
        step(msg);
        listener.onFinished(ok, msg);
    }

    private void step(String s) {
        listener.onStep(s);
        listener.onLog(Tr.t("Mise à jour : ") + s);
    }

    private void log(String s) { listener.onLog(Tr.t("Mise à jour : ") + s); }

    void close() { timer.shutdownNow(); }

    private static int be32(byte[] d, int p) {
        return ((d[p] & 0xFF) << 24) | ((d[p + 1] & 0xFF) << 16) | ((d[p + 2] & 0xFF) << 8) | (d[p + 3] & 0xFF);
    }

    static String resumeName(int r) {
        switch (r) {
            case RESUME_DATA_TRANSFER: return Tr.t("envoi des données");
            case RESUME_VALIDATION: return Tr.t("vérification");
            case RESUME_TRANSFER_COMPLETE: return Tr.t("transfert terminé");
            case RESUME_IN_PROGRESS: return Tr.t("redémarrage effectué");
            case RESUME_COMMIT: return Tr.t("validation");
            default: return "?" + r;
        }
    }

    /** Codes UPGRADE_HOST_ERROR / WARN de la bibliotheque Qualcomm (le code brut est toujours affiche). */
    static String errorName(int code) {
        String hex = String.format(" (0x%02X)", code);
        if (code >= 0x30 && code <= 0x35) return Tr.t("fichier mal formé ou tronqué") + hex;
        if (code >= 0x38 && code <= 0x3E) return Tr.t("signature ou contrôle du fichier refusé par le poste") + hex;
        switch (code) {
            case 0x13: return Tr.t("firmware prévu pour un autre modèle (variante différente)") + hex;
            case 0x14: return Tr.t("numéro de partition incorrect") + hex;
            case 0x15: return Tr.t("taille de partition incorrecte") + hex;
            case 0x17: case 0x40: case 0x41: case 0x42: case 0x50: case 0x51:
                return Tr.t("écriture de la mémoire du poste impossible") + hex;
            case 0x1A: return Tr.t("vérification de l'image refusée") + hex;
            case 0x1C: return Tr.t("échec de la mise à jour") + hex;
            case 0x1D: return Tr.t("poste pas prêt") + hex;
            case ERR_BATTERY_LOW: return Tr.t("batterie faible") + hex;
            case 0x22: return Tr.t("identifiant de mise à jour invalide") + hex;
            case 0x23: return Tr.t("poste en erreur") + hex;
            case 0x24: return Tr.t("mémoire du poste insuffisante") + hex;
            case 0x58: return Tr.t("fichier trop petit") + hex;
            case 0x59: return Tr.t("fichier trop grand") + hex;
            case ERR_SYNC_ID_DIFFERENT: return Tr.t("autre mise à jour en cours") + hex;
            default: return Tr.t("code") + hex;
        }
    }
}
