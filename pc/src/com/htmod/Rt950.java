/*
 * HTMOD : liaison avec un RD-55 Pro / RT-950 Pro (firmware Sarsat) par son module Bluetooth
 * basse consommation WX_UART2BLE, via « btbridge rt950 ».
 *
 * Le module est un pont serie transparent ; le poste parle le protocole btlink
 * (platform/drivers/BT/btlink_RD55.h du depot Sarsat_RT-950, le meme que son appli Android) :
 * trames A5 type seq len donnees crc (CRC-16/CCITT XMODEM), le poste repond type|0x80 et le
 * meme seq. L'appli interroge le poste (POLL) quelques fois par seconde : chaque reponse porte
 * l'etat du poste ou l'element suivant (station APRS, message, entree des decodeurs...).
 */
package com.htmod;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

final class Rt950 {
    interface Listener {
        /** Etat de la liaison : "searching", "connected", "lost", "off". */
        void onLink(String state, String detail);
        void onLog(String line);
        void onStatus(Status s);
        void onPanel(Panel p);
        void onDec(DecEntry e);
        void onTraffic(String line);
        void onAck(int state, int kind, int seq, int tries, String to);
        void onMsg(String src, String no, String text);
        void onStation(Station s);
        void onNote(String text);
        void onImgInfo(int state, String mode, int srcLine, int srcHeight, int images);
        void onImgRow(int row, byte[] pix);
        void onChanCount(int count, int max);
        void onChan(Channel c);
        void onChanLoading(boolean loading);
        void onChanNote(String note);
        /** Transfert de photo : "begin", "progress", "done", "error" (detail dans err). */
        void onXfer(String what, long done, long total, String err);
        /**
         * Recepteur HF du RT-950 (HFREAD) : etat courant, messages FT8 nouveaux
         * (du plus ancien au plus recent) et texte CW / RTTY ajoute depuis la derniere fois.
         */
        default void onHf(HfState hf, List<Ft8Msg> freshFt8, String textAdd) { }
    }

    /** Etat du poste (reponse POLL vide). */
    static final class Status {
        long freqHz;
        int rssi, kind = 0xFF, sstvState, sstvPct, rxMode = 0xFF, model = 1;
        boolean decoderOn, sstvTx;
        // RT-950, en queue du statut (absents = -1 : firmware plus ancien)
        int ssb = -1;       // patch SSB : 0 absent, 1 en memoire, 2 dans le firmware
        int sats = -1;      // satellites dans la table du poste (0 aucun)
        long satMade;       // quand l'appli a fait la table (UTC, 0 inconnu)
        int hf = -1;        // b7 ecran HF ouvert, b0-2 son decodeur (1 FT8, 2 SSTV, 3 CW, 4 RTTY)
        boolean hfOpen() { return hf >= 0 && (hf & 0x80) != 0; }
        int hfDec() { return hf < 0 ? 0 : hf & 7; }
    }

    /** Un message FT8 decode par le poste (HFREAD). */
    static final class Ft8Msg {
        long seq;           // son numero dans le poste (depuis son demarrage)
        long sod;           // seconde UTC du jour de son creneau, -1 inconnue
        int snr;            // dB dans 2500 Hz
        int dt;             // decalage, dixiemes de seconde
        int hz;             // frequence audio
        String text = "";
        long at;            // arrivee dans l'appli (ms)
        long uid;           // son numero unique dans l'appli (celui du poste repart a 1 au redemarrage)
        /** Indicatif et locator portes par le message, null s'il n'y en a pas. */
        String[] grid() { return callGrid(text); }
    }

    /** Etat du recepteur HF du RT-950 (onglet HF). */
    static final class HfState {
        boolean open;       // l'ecran HF du poste est ouvert
        int dec;            // 0 aucun, 1 FT8, 2 SSTV, 3 CW, 4 RTTY
        int mode;           // enum si4732_mode : 1 FM, 2 AM, 3 LSB, 4 USB
        long hz;
        int clock;          // horloge FT8 : 0 aucune, 1 manuelle, 2 GPS
        String status = ""; // ligne d'etat CW / RTTY
        String decName() { return dec >= 0 && dec < HF_DECS.length ? HF_DECS[dec] : "?"; }
        String modeName() { return mode >= 0 && mode < HF_MODES.length ? HF_MODES[mode] : "?"; }
    }
    static final String[] HF_DECS = {"—", "FT8", "SSTV", "CW", "RTTY"};
    static final String[] HF_MODES = {"—", "FM", "AM", "LSB", "USB"};

    static final class Vfo {
        long rxHz;
        int txOffHz, mode, chan;
        boolean memory, wide, aprs;
        char power = 'L';
        String name = "";
    }

    /** L'ecran principal du RT-950 (trame PANEL) : trois VFO et l'etat commun. */
    static final class Panel {
        int active, status, sql, charge, rssi;
        boolean dual;
        int vbat;
        long stepHz;
        final Vfo[] vfo = {new Vfo(), new Vfo(), new Vfo()};
    }

    /** Une entree du journal des decodeurs du poste (miroir de son ecran). */
    static final class DecEntry {
        int kind, sub, rssi, count, brg;
        long key, dist;
        boolean geo;
        final List<int[]> colors = new ArrayList<>();   // couleur declog de chaque ligne
        final List<String> lines = new ArrayList<>();
    }

    /** Une station APRS entendue par le poste. */
    static final class Station {
        String src = "", via = "";
        boolean hasPos;
        double lat, lon;
        char symT = '/', symC = ' ';
        int course = -1, speed = -1;
        Integer alt, brg;
        Long dist;
    }

    /** Un canal memoire du poste (34 octets sur le lien). */
    static final class Channel {
        int pos = CHAN_NEW;
        long rxHz = 145_500_000L, txHz = 145_500_000L;
        int powerMw = 1000, mode = 1, rxTone = -1, txTone = -1, rxDcs, txDcs;
        boolean wide = true, rxOnly, disc, am;
        String name = "";
    }

    static final int SOF = 0xA5;
    static final int HELLO = 1, BEGIN = 2, DATA = 3, END = 4, ABORT = 5;
    static final int MSGSTATE = 0x10, MSGSEND = 0x11, RPTSEND = 0x12, SARSEND = 0x13;
    static final int MSGRX = 0x14, STNRX = 0x15, POLL = 0x16, TRAFFIC = 0x17;
    static final int DECRX = 0x18, IMGINFO = 0x19, IMGREAD = 0x1A, SSTVTX = 0x1B;
    static final int MODESET = 0x1C, SPEED = 0x1D, PANEL = 0x1E, VFOSEL = 0x1F;
    static final int CHLIST = 0x20, CHREAD = 0x21, CHWRITE = 0x22, CHDEL = 0x23;
    static final int TIMESET = 0x24, HFREAD = 0x25;

    static final int ST_OK = 0, ST_REFUSED = 1, ST_FLASH = 2, ST_CHECKSUM = 3, ST_BADREQ = 4, ST_BUSY = 5;
    static final int CHAN_NEW = 0xFFFF, CHAN_APRS = 199;
    static final int FORMAT_JPEG = 1, FORMAT_SAT = 0x4B;    // 'K' : la table des satellites (RT-950)

    static final String[] KINDS = {"SARSAT", "APRS", "POCSAG", "SONDE", "SSTV", "ISM", "MARINE", "ACARS"};
    static final String[] SSTV_MODES = {"Scottie 1", "Martin 1", "PD90", "PD120", "Robot 36"};

    /** Table CTCSS du firmware, en dixiemes de Hz. */
    static final int[] CTCSS = {670, 693, 719, 744, 770, 797, 825, 854, 885, 915, 948, 974, 1000,
            1035, 1072, 1109, 1148, 1188, 1230, 1273, 1318, 1365, 1413, 1462,
            1514, 1567, 1598, 1622, 1655, 1679, 1713, 1738, 1773, 1799, 1835,
            1862, 1899, 1928, 1966, 1995, 2035, 2065, 2107, 2181, 2257, 2291,
            2336, 2418, 2503, 2541};

    static String statusText(int st) {
        switch (st) {
            case ST_OK: return Tr.t("terminé");
            case ST_REFUSED: return Tr.t("refusé : la zone image du poste contient d'autres données");
            case ST_FLASH: return Tr.t("erreur d'écriture dans la mémoire du poste");
            case ST_CHECKSUM: return Tr.t("l'image n'est pas arrivée intacte");
            case ST_BADREQ: return Tr.t("demande refusée par le poste");
            case ST_BUSY: return Tr.t("le poste est en train d'émettre une image");
            default: return Tr.t("réponse inconnue (") + st + ")";
        }
    }

    // ------------------------------------------------------------------ Protocole

    /** CRC-16/CCITT (XMODEM : polynome 0x1021, depart 0). */
    static int crc16(byte[] d, int from, int to, int start) {
        int crc = start;
        for (int i = from; i < to; i++) {
            crc ^= (d[i] & 0xFF) << 8;
            for (int b = 0; b < 8; b++) crc = (crc & 0x8000) != 0 ? ((crc << 1) ^ 0x1021) & 0xFFFF : (crc << 1) & 0xFFFF;
        }
        return crc;
    }

    /** Somme de controle de l'image stockee : chainee par blocs de 64 octets. */
    static int pictureCrc(byte[] data) {
        int s = 0;
        byte[] block = new byte[66];
        for (int o = 0; o < data.length; o += 64) {
            int n = Math.min(64, data.length - o);
            block[0] = (byte) (s >> 8);
            block[1] = (byte) s;
            System.arraycopy(data, o, block, 2, n);
            s = crc16(block, 0, n + 2, 0);
        }
        return s;
    }

    static byte[] frame(int type, int seq, byte[] payload) {
        int n = payload == null ? 0 : payload.length;
        byte[] out = new byte[n + 6];
        out[0] = (byte) SOF;
        out[1] = (byte) type;
        out[2] = (byte) seq;
        out[3] = (byte) n;
        if (n > 0) System.arraycopy(payload, 0, out, 4, n);
        int crc = crc16(out, 1, 4 + n, 0);
        out[4 + n] = (byte) (crc >> 8);
        out[5 + n] = (byte) crc;
        return out;
    }

    static final class Reply {
        final int type, seq;
        final byte[] payload;
        Reply(int type, int seq, byte[] payload) { this.type = type; this.seq = seq; this.payload = payload; }
    }

    /** Reassemble les reponses du poste : une reponse peut arriver coupee ou collee a la suivante. */
    static final class Parser {
        private byte[] buf = new byte[0];

        List<Reply> feed(byte[] chunk) {
            byte[] b = new byte[buf.length + chunk.length];
            System.arraycopy(buf, 0, b, 0, buf.length);
            System.arraycopy(chunk, 0, b, buf.length, chunk.length);
            List<Reply> out = new ArrayList<>();
            int i = 0;
            while (i < b.length) {
                if ((b[i] & 0xFF) != SOF) { i++; continue; }
                if (b.length - i < 4) break;
                int t = b[i + 1] & 0x7F;    // un type hors protocole = pas un debut de trame
                if (!(t >= HELLO && t <= ABORT) && !(t >= MSGSTATE && t <= HFREAD)) { i++; continue; }
                int n = b[i + 3] & 0xFF;
                if (n > 168) { i++; continue; }           // IMGREAD 161, DECRX <= 160
                if (b.length - i < n + 6) break;
                int crc = crc16(b, i + 1, i + 4 + n, 0);
                int got = ((b[i + 4 + n] & 0xFF) << 8) | (b[i + 5 + n] & 0xFF);
                if (crc == got) {
                    byte[] p = new byte[n];
                    System.arraycopy(b, i + 4, p, 0, n);
                    out.add(new Reply(b[i + 1] & 0xFF, b[i + 2] & 0xFF, p));
                    i += n + 6;
                } else i++;
            }
            buf = new byte[b.length - i];
            System.arraycopy(b, i, buf, 0, buf.length);
            return out;
        }
    }

    private static int u8(byte[] p, int a) { return p[a] & 0xFF; }
    private static int u16(byte[] p, int a) { return u8(p, a) | (u8(p, a + 1) << 8); }
    private static int s16(byte[] p, int a) { return (short) u16(p, a); }
    private static long u32(byte[] p, int a) {
        return (u8(p, a) | ((long) u8(p, a + 1) << 8) | ((long) u8(p, a + 2) << 16) | ((long) u8(p, a + 3) << 24));
    }
    private static int s32(byte[] p, int a) { return (int) u32(p, a); }
    private static byte[] le16(int v) { return new byte[]{(byte) v, (byte) (v >> 8)}; }
    private static byte[] le32(long v) { return new byte[]{(byte) v, (byte) (v >> 8), (byte) (v >> 16), (byte) (v >> 24)}; }

    private static String cstr(byte[] p, int from, int maxlen) {
        int n = 0;
        while (n < maxlen && from + n < p.length && p[from + n] != 0) n++;
        return new String(p, from, n, StandardCharsets.ISO_8859_1).trim();
    }

    private static byte[] cat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    // ------------------------------------------------------------------ Session

    private final File bridgeExe;
    private volatile Listener listener;
    private volatile boolean wanted;
    private volatile boolean connected;
    private volatile String targetMac; // profil : module BLE precis a cibler (null = recherche par nom)
    private Thread thread;
    private Process proc;
    private OutputStream toBridge;
    private int seq;
    private volatile boolean lending;       // la photo emprunte la liaison : pause du poll
    private volatile boolean pollFast;
    private volatile boolean fast;          // module passe a 115200 bauds
    private volatile boolean hasControl;    // caracteristique FF31 presente (RT-950)
    private volatile LinkedBlockingQueue<Reply> xferQ;      // reponses 1..5 pendant un transfert
    private volatile LinkedBlockingQueue<Reply> speedQ;     // reponses SPEED pendant le changement de vitesse
    private volatile boolean xferAbort;
    private final Object kick = new Object();

    // ecran du RT-950
    private volatile boolean panelWatch;
    private long panelAsked;
    // image SSTV recue
    private volatile boolean imgWatch;
    private final ArrayDeque<Integer> imgDirty = new ArrayDeque<>();
    private long imgInfoAt, imgInfoAsked, imgLastLines = -1;
    private int imgLastRow, imgLastState, reqTick;
    private boolean imgSeen;
    // canaux memoire
    private final ArrayDeque<Integer> chanQueue = new ArrayDeque<>();
    private volatile boolean chanListWanted;
    private long chanListAsked, chanWaitUntil;
    private int chanSerial = -1, chanSeen = -1, chanTick;
    // recepteur HF (FT8, CW / RTTY) du RT-950
    private volatile boolean hfWatch;       // l'onglet HF est visible
    private volatile boolean statusHfOpen;  // l'ecran HF du poste est ouvert (dernier statut POLL)
    private long hfAsked;
    private int hfTick;
    private long ft8Last;                    // numero du dernier message FT8 que l'appli a (0 aucun)
    private long txtPos;                     // position du prochain caractere CW / RTTY voulu
    private boolean txtSynced;
    private volatile boolean hfMore;         // le poste a d'autres FT8 ou du texte en avance
    private long ft8Uid;                     // compteur des messages FT8 dans l'appli (uid unique)

    Rt950(File bridgeExe) { this.bridgeExe = bridgeExe; }

    void setListener(Listener l) { listener = l; }

    boolean isRunning() { return wanted; }
    boolean isConnected() { return connected; }
    boolean isFast() { return fast; }

    void start() { start(null); }

    /** Demarre la liaison ; mac non nul = cible ce module BLE precis (profil), sinon recherche par nom. */
    void start(String mac) {
        if (wanted) return;
        targetMac = mac;
        wanted = true;
        thread = new Thread(this::run, "htmod-rt950");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        wanted = false;
        Process p = proc;
        if (p != null) p.destroy();
        synchronized (kick) { kick.notifyAll(); }
    }

    private void run() {
        while (wanted) {
            try {
                serve();
                if (wanted) lost(Tr.t("liaison coupée"));
            } catch (Exception e) {
                if (!wanted) break;
                lost(e.getMessage() == null ? e.toString() : e.getMessage());
            }
            if (!wanted) break;
            try { Thread.sleep(5000); } catch (InterruptedException ignore) { }
        }
        connected = false;
        Listener l = listener;
        if (l != null) l.onLink("off", "");
    }

    private void lost(String why) {
        connected = false;
        log(Tr.t("liaison coupée : ") + why);
        Listener l = listener;
        if (l != null) l.onLink("lost", why);
    }

    private void log(String line) {
        Listener l = listener;
        if (l != null) l.onLog(line);
    }

    private void serve() throws IOException {
        Listener l = listener;
        if (l != null) l.onLink("searching", "");
        connected = false;
        fast = false;
        hasControl = false;
        lending = false;
        imgSeen = false;
        imgDirty.clear();
        imgLastLines = -1;
        imgLastRow = imgLastState = 0;
        chanQueue.clear();
        chanSerial = chanSeen = -1;
        chanWaitUntil = 0;
        statusHfOpen = false;
        hfMore = false;
        ft8Last = 0;
        txtPos = 0;
        txtSynced = false;

        proc = (targetMac == null
                ? new ProcessBuilder(bridgeExe.getAbsolutePath(), "rt950")
                : new ProcessBuilder(bridgeExe.getAbsolutePath(), "rt950", targetMac)).start();
        toBridge = proc.getOutputStream();
        Process p = proc;
        Thread err = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) log("btbridge : " + line);
            } catch (IOException ignore) { }
        }, "htmod-rt950-err");
        err.setDaemon(true);
        err.start();

        Thread poller = null;
        try (DataInputStream in = new DataInputStream(p.getInputStream())) {
            Parser parser = new Parser();
            while (true) {
                int ch = in.read();
                if (ch < 0) break;
                int len = in.readInt();
                if (len < 0 || len > 1 << 20) break;
                byte[] data = new byte[len];
                in.readFully(data);
                if (ch == 0) {
                    for (Reply r : parser.feed(data)) dispatch(r);
                } else if (ch == 2) {
                    String ev = new String(data, StandardCharsets.UTF_8);
                    log("Bluetooth : " + ev);
                    if (ev.startsWith("connected 0 rt950")) {
                        hasControl = ev.endsWith(" ctl");
                        connected = true;
                        if (l != null) l.onLink("connected", "");
                        poller = new Thread(this::pollLoop, "htmod-rt950-poll");
                        poller.setDaemon(true);
                        poller.start();
                        Thread speed = new Thread(this::speedUp, "htmod-rt950-speed");
                        speed.setDaemon(true);
                        speed.start();
                    } else if (ev.startsWith("error poste introuvable") || ev.startsWith("error ce n'est pas")
                            || ev.startsWith("error caracteristique") || ev.startsWith("error abonnement")
                            || ev.startsWith("error pas d'appareil")) {
                        throw new IOException(ev.substring(6));
                    }
                }
            }
        } finally {
            connected = false;
            if (poller != null) poller.interrupt();
            p.destroy();
            proc = null;
            toBridge = null;
        }
    }

    private int nextSeq() {
        synchronized (this) {
            seq = seq % 255 + 1;
            return seq;
        }
    }

    /** Ecrit une trame sur le canal donne du pont (0 = FFE1, 4 = FF31). */
    private void write(int ch, byte[] data) throws IOException {
        OutputStream out = toBridge;
        if (out == null || !connected) throw new IOException(Tr.t("liaison fermée"));
        synchronized (this) {
            byte[] h = {(byte) ch, (byte) (data.length >> 24), (byte) (data.length >> 16), (byte) (data.length >> 8), (byte) data.length};
            out.write(h);
            out.write(data);
            out.flush();
        }
    }

    private boolean send(int type, byte[] payload) {
        try {
            write(0, frame(type, nextSeq(), payload));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ Vitesse du module (RT-950)

    /**
     * RT-950 Pro : son module demarre a 9600 bauds cote poste. On demande au poste de passer a
     * 115200 (trame SPEED), puis au module (20 octets sur sa caracteristique de commande FF31 :
     * 3F 3F 3F 3F, le selecteur, 15 valeurs 0..98 — il repond une cle sur FFE1, ignoree par le
     * reassembleur). Un poste qui ne connait pas SPEED, ou un module sans FF31 (RD-55), reste
     * comme il est ; si le poste ne repond plus apres le changement, le module est remis a 9600.
     */
    private void speedUp() {
        try { Thread.sleep(400); } catch (InterruptedException ignore) { return; }
        LinkedBlockingQueue<Reply> q = new LinkedBlockingQueue<>();
        speedQ = q;
        try {
            Integer cur = askSpeed(q, 2);
            if (cur == null) cur = askSpeed(q, 2);
            if (cur == null) { send(MSGSTATE, null); return; }  // le poste ne connait pas SPEED : 9600
            if (!hasControl) { send(MSGSTATE, null); return; }
            moduleSpeed(2);
            Integer v = askSpeed(q, 0xFF);
            if (v == null) v = askSpeed(q, 0xFF);
            if (v != null && v == 2) {
                fast = true;
                log(Tr.t("module à 115200 bauds"));
            } else {
                moduleSpeed(0);                                 // retour : le poste suit de lui-meme
                try { Thread.sleep(1500); } catch (InterruptedException ignore) { }
            }
        } catch (IOException ignore) {
        } finally {
            speedQ = null;
            // rattrapage : ou en est l'ack (le poste a continue sans nous)
            send(MSGSTATE, null);
            Listener l = listener;
            if (l != null && connected) l.onLink("connected", fast ? "115200" : "9600");
        }
    }

    private Integer askSpeed(LinkedBlockingQueue<Reply> q, int sel) throws IOException {
        q.clear();
        int sq = nextSeq();
        write(0, frame(SPEED, sq, new byte[]{(byte) sel}));
        long end = System.currentTimeMillis() + 700;
        while (true) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) return null;
            Reply r;
            try { r = q.poll(left, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { return null; }
            if (r == null) return null;
            if (r.type == (SPEED | 0x80) && r.seq == sq && r.payload.length >= 2) return u8(r.payload, 1);
        }
    }

    private void moduleSpeed(int sel) throws IOException {
        byte[] v = new byte[20];
        java.util.Random rnd = new java.util.Random();
        for (int i = 0; i < 20; i++) v[i] = i < 4 ? 0x3F : i == 4 ? (byte) sel : (byte) rnd.nextInt(99);
        write(4, v);
        try { Thread.sleep(250); } catch (InterruptedException ignore) { }  // le module change de vitesse
    }

    // ------------------------------------------------------------------ Interrogation reguliere

    private void pollLoop() {
        int fails = 0;
        while (connected && wanted) {
            if (!lending) {
                byte[] req = nextRequest();
                try {
                    write(0, req);
                    fails = 0;
                } catch (IOException e) {
                    if (++fails % 5 == 1) log(Tr.t("POLL écriture en échec"));
                }
            }
            boolean busy;
            synchronized (imgDirty) { busy = imgWatch && !imgDirty.isEmpty(); }
            long wait = (pollFast || busy) ? 120 : 350;
            synchronized (kick) {
                try { kick.wait(wait); } catch (InterruptedException e) { return; }
            }
        }
    }

    /** La prochaine requete : POLL d'ordinaire ; canaux, ecran et image quand leurs vues sont visibles. */
    private byte[] nextRequest() {
        long now = System.currentTimeMillis();
        chanTick++;
        if (chanListWanted && now - chanListAsked > 400) {
            chanListAsked = now;
            return frame(CHLIST, nextSeq(), null);
        }
        if (chanTick % 3 != 0) {
            Integer pos = null;
            synchronized (chanQueue) {
                pos = chanQueue.pollFirst();
                if (pos != null) chanQueue.addLast(pos);    // retiree a la reponse seulement
            }
            if (pos != null) return frame(CHREAD, nextSeq(), le16(pos));
        }
        if (panelWatch && now - panelAsked > 500) {
            panelAsked = now;
            return frame(PANEL, nextSeq(), null);
        }
        // Recepteur HF du RT-950 : FT8 et texte CW / RTTY, chaque seconde quand son ecran
        // est ouvert (ou l'onglet HF visible), aussitot tant que le poste en a d'autres.
        if (hfWatch || statusHfOpen) {
            hfTick++;
            if ((hfMore && hfTick % 3 != 0) || now - hfAsked > 1000) {
                hfAsked = now;
                return frame(HFREAD, nextSeq(), cat(le32(ft8Last), le32(txtPos)));
            }
        }
        if (imgWatch) {
            reqTick++;
            if (now - Math.max(imgInfoAt, imgInfoAsked) > 1500) {
                imgInfoAsked = now;
                return frame(IMGINFO, nextSeq(), null);
            }
            if (reqTick % 4 != 0) {
                Integer row = null;
                synchronized (imgDirty) {
                    row = imgDirty.pollFirst();
                    if (row != null) imgDirty.addLast(row); // retiree a la reponse seulement
                }
                if (row != null) return frame(IMGREAD, nextSeq(), new byte[]{(byte) (int) row});
            }
        }
        return frame(POLL, nextSeq(), null);
    }

    // ------------------------------------------------------------------ Tri des reponses

    private void dispatch(Reply r) {
        Listener l = listener;
        if (l == null) return;
        int t = r.type & 0x7F;
        byte[] p = r.payload;

        LinkedBlockingQueue<Reply> xq = xferQ;
        if (t <= ABORT && xq != null) { xq.offer(r); return; }  // un transfert est en cours
        LinkedBlockingQueue<Reply> sq = speedQ;
        if (t == SPEED && sq != null) { sq.offer(r); return; }

        switch (t) {
            case POLL: {
                if (p.length >= 10) {
                    Status s = new Status();
                    s.freqHz = u32(p, 0);
                    s.rssi = s16(p, 4);
                    s.kind = u8(p, 6);
                    s.decoderOn = (u8(p, 7) & 1) != 0;
                    s.sstvTx = (u8(p, 7) & 2) != 0;
                    s.sstvState = u8(p, 8);
                    s.sstvPct = u8(p, 9);
                    s.rxMode = p.length >= 11 ? u8(p, 10) : 0xFF;
                    s.model = p.length >= 12 ? u8(p, 11) : 1;
                    s.ssb = p.length >= 13 ? u8(p, 12) : -1;
                    s.sats = p.length >= 18 ? u8(p, 13) : -1;
                    s.satMade = p.length >= 18 ? u32(p, 14) : 0;
                    s.hf = p.length >= 19 ? u8(p, 18) : -1;
                    statusHfOpen = s.hfOpen();
                    l.onStatus(s);
                }
                pollFast = false;
                return;
            }
            case CHLIST: onChList(l, p); return;
            case CHREAD: {
                if (p.length < 3) return;
                int pos = u16(p, 1);
                boolean left;
                synchronized (chanQueue) {
                    chanQueue.remove(pos);
                    left = !chanQueue.isEmpty();
                }
                if (u8(p, 0) == ST_OK && p.length >= 3 + 34) l.onChan(parseChannel(pos, p, 3));
                l.onChanLoading(left);
                return;
            }
            case CHWRITE:
            case CHDEL:
                return;             // l'issue vient par CHLIST (compteur serial)
            case PANEL: {
                if (p.length < 13 + 3 * 25) return;
                Panel pan = new Panel();
                pan.active = Math.min(u8(p, 0), 2);
                pan.status = u8(p, 1);
                pan.dual = (u8(p, 2) & 1) != 0;
                pan.sql = u8(p, 3);
                pan.vbat = u16(p, 4);
                pan.charge = u8(p, 6);
                pan.rssi = s16(p, 7);
                pan.stepHz = u32(p, 9);
                for (int i = 0; i < 3; i++) {
                    int o = 13 + i * 25;
                    Vfo v = pan.vfo[i];
                    v.rxHz = u32(p, o);
                    v.txOffHz = s32(p, o + 4);
                    v.mode = u8(p, o + 8);
                    int fl = u8(p, o + 9);
                    v.memory = (fl & 1) != 0;
                    v.wide = (fl & 2) != 0;
                    v.aprs = (fl & 4) != 0;
                    v.chan = u16(p, o + 10);
                    int pw = u8(p, o + 12);
                    v.power = pw >= 32 && pw < 127 ? (char) pw : '?';
                    v.name = cstr(p, o + 13, 12);
                }
                l.onPanel(pan);
                return;
            }
            case HFREAD:
                onHfRead(l, p);
                return;
            default:
                break;
        }

        if (t == STNRX || t == MSGRX || t == TRAFFIC || t == DECRX) pollFast = true;

        switch (t) {
            case DECRX: {
                if (p.length < 19) return;
                DecEntry e = new DecEntry();
                e.kind = u8(p, 0);
                e.sub = u8(p, 1);
                e.rssi = p[2];
                e.count = u16(p, 3);
                e.key = u32(p, 5);
                e.geo = p[9] != 0;
                e.brg = u16(p, 10);
                e.dist = u32(p, 12);
                int n = u8(p, 18), pos = 19;
                for (int i = 0; i < n; i++) {
                    if (pos + 2 > p.length) break;
                    int c = u8(p, pos), len = u8(p, pos + 1);
                    if (pos + 2 + len > p.length) break;
                    e.colors.add(new int[]{c});
                    e.lines.add(new String(p, pos + 2, len, StandardCharsets.ISO_8859_1));
                    pos += 2 + len;
                }
                l.onDec(e);
                return;
            }
            case IMGINFO: {
                if (p.length < 28) return;
                int stt = u8(p, 0);
                int srcLine = u16(p, 4), srcHeight = u16(p, 6);
                long lines = u32(p, 8);
                imgInfoAt = System.currentTimeMillis();
                synchronized (imgDirty) {
                    if (stt != 0 && !imgSeen) {                 // premiere vue : tout tirer
                        imgSeen = true;
                        for (int row = 0; row < 128; row++) if (!imgDirty.contains(row)) imgDirty.addLast(row);
                    }
                    if (lines < imgLastLines) imgLastRow = 0;   // nouvelle image commencee
                    if (lines != imgLastLines) {
                        int newRow = srcHeight > 0 ? Math.max(0, Math.min(127, srcLine * 127 / srcHeight)) : 0;
                        for (int row = imgLastRow; row <= newRow; row++)
                            if (!imgDirty.contains(row)) imgDirty.addLast(row);
                        imgLastRow = newRow;
                        imgLastLines = lines;
                    }
                    if (stt == 2 && imgLastState != 2) {        // finie : une passe complete
                        for (int row = 0; row < 128; row++) if (!imgDirty.contains(row)) imgDirty.addLast(row);
                    }
                    imgLastState = stt;
                }
                l.onImgInfo(stt, cstr(p, 14, 14), srcLine, srcHeight, u16(p, 12));
                return;
            }
            case IMGREAD: {
                if (p.length >= 1 + 160) {
                    int row = u8(p, 0);
                    if (row < 128) {
                        boolean more;
                        synchronized (imgDirty) {
                            imgDirty.remove(row);
                            more = !imgDirty.isEmpty();
                        }
                        byte[] pix = new byte[160];
                        System.arraycopy(p, 1, pix, 0, 160);
                        l.onImgRow(row, pix);
                        if (more) synchronized (kick) { kick.notifyAll(); }     // la prochaine part tout de suite
                    }
                } else synchronized (imgDirty) { imgDirty.clear(); }            // rien a lire
                return;
            }
            case TRAFFIC:
                l.onTraffic(new String(p, StandardCharsets.ISO_8859_1).trim());
                return;
            case MSGSTATE:
                if (p.length >= 14) l.onAck(u8(p, 0), u8(p, 1), u8(p, 2), u8(p, 3), cstr(p, 4, 10));
                return;
            case MSGRX:
                if (p.length >= 18) l.onMsg(cstr(p, 0, 10), cstr(p, 10, 8), cstr(p, 18, p.length - 18));
                return;
            case STNRX: {
                if (p.length < 35) return;
                Station s = new Station();
                s.src = cstr(p, 0, 10);
                if (s.src.isEmpty()) return;
                s.hasPos = p.length > 60 ? p[60] != 0 : (s32(p, 10) != 0 || s32(p, 14) != 0);
                s.lat = s32(p, 10) / 1e5;
                s.lon = s32(p, 14) / 1e5;
                s.symT = (char) u8(p, 18);
                s.symC = (char) u8(p, 19);
                s.course = s16(p, 20);
                s.speed = s16(p, 22);
                int alt = s32(p, 24);
                s.alt = alt == Integer.MIN_VALUE ? null : alt;
                if (p[34] != 0) {
                    s.dist = u32(p, 28);
                    s.brg = u16(p, 32);
                }
                s.via = cstr(p, 35, 25);
                l.onStation(s);
                return;
            }
            case MSGSEND:
            case RPTSEND:
            case SARSEND:
                if (p.length > 0 && u8(p, 0) != ST_OK)
                    l.onNote(Tr.t("le poste a refusé l'envoi : indicatif (Call) réglé ? mode FM ?"));
                return;
            case SSTVTX:
                if (p.length > 0) {
                    switch (u8(p, 0)) {
                        case ST_OK: l.onNote(""); break;
                        case ST_REFUSED: l.onNote(Tr.t("pas de photo dans le poste : envoyez-en une (vue Photo)")); break;
                        case ST_BUSY: l.onNote(Tr.t("le poste émet déjà une image")); break;
                        default: l.onNote(Tr.t("émission SSTV refusée par le poste"));
                    }
                }
                return;
            case MODESET:
                if (p.length > 0 && u8(p, 0) != ST_OK) l.onNote(Tr.t("changement de mode refusé par le poste"));
                return;
            default:
                break;
        }
    }

    /** Decode une reponse HFREAD et previent le Listener (etat, FT8 nouveaux, texte ajoute). */
    private void onHfRead(Listener l, byte[] p) {
        if (p.length < 25) return;
        int sl = u8(p, 24);
        int k = 25 + sl;
        if (k > p.length) return;
        String status = new String(p, 25, sl, StandardCharsets.ISO_8859_1);
        long first = u32(p, 10);
        int nf = u8(p, 14);
        long now = System.currentTimeMillis();
        List<Ft8Msg> msgs = new ArrayList<>(nf);
        for (int i = 0; i < nf; i++) {
            if (k + 9 > p.length) return;
            int tl = u8(p, k + 8);
            if (k + 9 + tl > p.length) return;
            Ft8Msg m = new Ft8Msg();
            long sod = u32(p, k);
            m.seq = first + i;
            m.sod = sod == 0xFFFFFFFFL ? -1 : sod;
            m.snr = p[k + 4];
            m.dt = p[k + 5];
            m.hz = u16(p, k + 6);
            m.text = new String(p, k + 9, tl, StandardCharsets.ISO_8859_1).trim();
            m.at = now;
            msgs.add(m);
            k += 9 + tl;
        }
        int nt = u8(p, 23);
        if (k + nt > p.length) return;
        int f = u8(p, 0);
        HfState hf = new HfState();
        hf.open = (f & 1) != 0;
        hf.dec = (f >> 1) & 7;
        hf.clock = (f >> 4) & 3;
        hf.mode = u8(p, 1);
        hf.hz = u32(p, 2);
        hf.status = status;
        long ft8Newest = u32(p, 6);
        long txtTotal = u32(p, 15);
        long txtStart = u32(p, 19);
        String text = new String(p, k, nt, StandardCharsets.ISO_8859_1);

        // FT8 : une numerotation qui recule = le poste a redemarre
        if (ft8Newest < ft8Last) ft8Last = 0;
        List<Ft8Msg> fresh = new ArrayList<>();
        for (Ft8Msg m : msgs) if (m.seq > ft8Last) { m.uid = ++ft8Uid; fresh.add(m); }
        if (!msgs.isEmpty()) ft8Last = Math.max(ft8Last, msgs.get(msgs.size() - 1).seq);
        else if (first > ft8Newest) ft8Last = ft8Newest;   // effaces dans le poste
        // texte : un total qui recule = redemarrage ; un saut = des caracteres perdus
        if (txtTotal < txtPos) txtPos = txtStart;
        String add = "";
        if (txtSynced && txtStart > txtPos) add = " … ";
        add += text;
        txtPos = txtStart + text.length();
        txtSynced = true;
        hfMore = ft8Newest > ft8Last || txtTotal > txtPos;

        l.onHf(hf, fresh, add);
    }

    /**
     * L'indicatif et le locator d'un message FT8 standard (« CQ F4DVK JN18 »,
     * « F4ABC F4DVK R JN18 »...), ou null. Le locator est le dernier mot (carre de
     * 4 caracteres, RR73 n'en est pas un), l'indicatif celui qui le precede.
     */
    static String[] callGrid(String text) {
        String[] w = text.trim().split("\\s+");
        if (w.length < 2) return null;
        String g = w[w.length - 1].toUpperCase(java.util.Locale.ROOT);
        if (!g.matches("[A-R]{2}[0-9]{2}") || g.equals("RR73")) return null;
        int i = w.length - 2;
        if (w[i].equals("R") && i > 0) i--;
        String call = w[i].replace("<", "").replace(">", "").toUpperCase(java.util.Locale.ROOT);
        if (!isCall(call)) return null;
        return new String[]{call, g};
    }

    /** Un indicatif plausible : lettres et chiffres (un / pour les portables), au moins un de chaque. */
    static boolean isCall(String s) {
        if (s.length() < 3 || s.length() > 11) return false;
        boolean digit = false, letter = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isDigit(c)) digit = true;
            else if (Character.isLetter(c)) letter = true;
            else if (c != '/') return false;
        }
        return digit && letter;
    }

    /** Le centre d'un carre Maidenhead de 4 caracteres : {latitude, longitude}. */
    static double[] gridCenter(String grid) {
        String g = grid.toUpperCase(java.util.Locale.ROOT);
        double lon = (g.charAt(0) - 'A') * 20.0 - 180.0 + (g.charAt(2) - '0') * 2.0 + 1.0;
        double lat = (g.charAt(1) - 'A') * 10.0 - 90.0 + (g.charAt(3) - '0') * 1.0 + 0.5;
        return new double[]{lat, lon};
    }

    private void onChList(Listener l, byte[] p) {
        if (p.length < 6) return;
        int n = u16(p, 0), mx = u16(p, 2);
        int result = u8(p, 4), serial = u8(p, 5);
        long now = System.currentTimeMillis();
        chanSeen = serial;
        if (chanWaitUntil != 0) {
            // un changement est en cours : on attend que le compteur bouge
            if (chanSerial == -1) {
                if (now < chanWaitUntil - 5000) return;
            } else if (serial == chanSerial && now < chanWaitUntil) return;
            String note;
            if (chanSerial != -1 && serial == chanSerial) note = Tr.t("Le poste n'a pas confirmé le changement.");
            else if (result != ST_OK) note = Tr.t("Le poste n'a pas pu enregistrer (mémoire pleine ?).");
            else note = "";
            chanWaitUntil = 0;
            chanSerial = -1;
            l.onChanNote(note);
        }
        chanListWanted = false;
        synchronized (chanQueue) {
            chanQueue.clear();
            for (int i = 0; i < n; i++) chanQueue.addLast(i);
            chanQueue.addLast(CHAN_APRS);
        }
        l.onChanCount(n, mx);
    }

    static Channel parseChannel(int pos, byte[] p, int at) {
        Channel c = new Channel();
        c.pos = pos;
        c.rxHz = u32(p, at);
        c.txHz = u32(p, at + 4);
        c.powerMw = (int) u32(p, at + 8);
        int fl = u8(p, at + 12);
        c.wide = (fl & 1) != 0;
        c.rxOnly = (fl & 4) != 0;
        c.disc = (fl & 8) != 0;
        c.am = (fl & 16) != 0;
        c.mode = u8(p, at + 13);
        int rt = u8(p, at + 14), tt = u8(p, at + 15);
        c.rxTone = (rt & 0x80) != 0 && (rt & 0x7F) < CTCSS.length ? rt & 0x7F : -1;
        c.txTone = (tt & 0x80) != 0 && (tt & 0x7F) < CTCSS.length ? tt & 0x7F : -1;
        c.rxDcs = u8(p, at + 16);
        c.txDcs = u8(p, at + 17);
        c.name = cstr(p, at + 18, 16);
        return c;
    }

    static byte[] channelWire(Channel c) {
        byte[] b = new byte[34];
        System.arraycopy(le32(c.rxHz), 0, b, 0, 4);
        System.arraycopy(le32(c.txHz), 0, b, 4, 4);
        System.arraycopy(le32(c.powerMw), 0, b, 8, 4);
        b[12] = (byte) ((c.wide ? 1 : 0) | (c.rxOnly ? 4 : 0) | (c.disc ? 8 : 0) | (c.am ? 16 : 0));
        b[13] = (byte) c.mode;
        b[14] = (byte) (c.rxTone >= 0 ? 0x80 | c.rxTone : 0);
        b[15] = (byte) (c.txTone >= 0 ? 0x80 | c.txTone : 0);
        b[16] = (byte) c.rxDcs;
        b[17] = (byte) c.txDcs;
        byte[] n = c.name.getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(n, 0, b, 18, Math.min(n.length, 16));
        return b;
    }

    // ------------------------------------------------------------------ Commandes

    /** Message libre : destinataire (9 caracteres au plus) et texte (67, norme APRS). */
    boolean sendMessage(String to, String text) {
        byte[] tb = to.toUpperCase(java.util.Locale.ROOT).getBytes(StandardCharsets.ISO_8859_1);
        byte[] xb = text.getBytes(StandardCharsets.ISO_8859_1);
        byte[] p = new byte[10 + Math.min(xb.length, 67)];
        System.arraycopy(tb, 0, p, 0, Math.min(tb.length, 9));
        System.arraycopy(xb, 0, p, 10, Math.min(xb.length, 67));
        return send(MSGSEND, p);
    }

    /** Report 121 MHz : signal 0-9 (0 = balise pas entendue), cap 0-359. */
    boolean sendReport(int sig, int dir) {
        int d = sig == 0 ? 0xFFFF : Math.max(0, Math.min(359, dir));
        return send(RPTSEND, new byte[]{(byte) Math.max(0, Math.min(9, sig)), (byte) d, (byte) (d >> 8)});
    }

    /** Report de la derniere balise 406 decodee par le poste. */
    boolean sendSarsat() { return send(SARSEND, null); }

    /**
     * Bascule le poste de mode (telecommande) : kind = enum decoderKind du firmware
     * (0 SARSAT ... 7 ACARS), 0xFF = retour FM ; freqHz 0 = celle du mode ; rxMode
     * (canal FM seulement) = b0-1 FM/DISC/AM + b4 etroit, 0xFF = inchange.
     */
    boolean setMode(int kind, long freqHz, int rxMode) {
        return send(MODESET, cat(new byte[]{(byte) kind}, cat(le32(freqHz), new byte[]{(byte) rxMode})));
    }

    /** VFO en service du RT-950 (0 = A, 1 = B, 2 = C), comme sa touche A/B/C. */
    boolean vfoSel(int vfo) { return send(VFOSEL, new byte[]{(byte) vfo}); }

    /** Emet la photo stockee dans le poste (indice dans SSTV_MODES), 0xFF = stop. */
    boolean sstvTx(int mode) { return send(SSTVTX, new byte[]{(byte) mode}); }

    /** La vue Ecran est visible : demander au poste ce que montre le sien. */
    void watchPanel(boolean on) {
        panelWatch = on;
        panelAsked = 0;
    }

    /** La vue SSTV est visible : tirer l'image du poste. */
    void watchImage(boolean on) {
        imgWatch = on;
        if (on) { imgInfoAt = 0; imgInfoAsked = 0; }
        else synchronized (imgDirty) { imgDirty.clear(); }
    }

    /** L'onglet HF est visible : interroger le recepteur HF du poste (FT8, CW / RTTY). */
    void watchHf(boolean on) {
        hfWatch = on;
        if (on) hfAsked = 0;
    }

    /** Regle l'horloge du poste (UTC, secondes depuis 1970), pour les satellites et le FT8. */
    boolean sendTime(long utcSeconds) { return send(TIMESET, le32(utcSeconds)); }

    /** Relit la liste des canaux du poste. */
    void refreshChannels() {
        chanWaitUntil = 0;
        chanSerial = -1;
        chanListAsked = 0;
        chanListWanted = true;
        Listener l = listener;
        if (l != null) l.onChanLoading(true);
    }

    private void changeChannel(int type, byte[] payload) {
        chanSerial = chanSeen;                  // le compteur d'avant ; -1 : inconnu
        chanWaitUntil = System.currentTimeMillis() + 6000;
        chanListAsked = 0;
        chanListWanted = true;                  // CHLIST jusqu'a voir le compteur bouger
        Listener l = listener;
        if (l != null) l.onChanLoading(true);
        send(type, payload);
    }

    /** Ecrit un canal : a sa position, ou a la fin de la liste s'il est nouveau (pos = CHAN_NEW). */
    void saveChannel(Channel c) { changeChannel(CHWRITE, cat(le16(c.pos), channelWire(c))); }

    /** Supprime un canal : les suivants remontent d'un rang. */
    void deleteChannel(int pos) { changeChannel(CHDEL, le16(pos)); }

    // ------------------------------------------------------------------ Transfert de photo

    void abortPicture() { xferAbort = true; }

    /** Envoie l'image (JPEG) au poste, dans son propre fil ; l'avancement par Listener.onXfer. */
    void sendPicture(byte[] data) {
        xferAbort = false;
        Thread t = new Thread(() -> transfer(data, FORMAT_JPEG), "htmod-rt950-photo");
        t.setDaemon(true);
        t.start();
    }

    /** Envoie la table des satellites (core/sattable.h) au poste ; l'avancement par Listener.onXfer. */
    void sendSatTable(byte[] data) {
        xferAbort = false;
        Thread t = new Thread(() -> transfer(data, FORMAT_SAT), "htmod-rt950-sat");
        t.setDaemon(true);
        t.start();
    }

    /** Memes reponses que l'image, formulees pour la table des satellites. */
    static String satStatusText(int st) {
        switch (st) {
            case ST_REFUSED: return Tr.t("refusé : la zone des satellites du poste contient d'autres données");
            case ST_CHECKSUM: return Tr.t("la table des satellites n'est pas arrivée intacte");
            case ST_BADREQ: return Tr.t("table des satellites refusée par le poste (firmware trop ancien ?)");
            default: return statusText(st);
        }
    }

    private byte[] askX(LinkedBlockingQueue<Reply> q, int type, byte[] payload, long timeoutMs, int tries) throws IOException {
        for (int attempt = 0; attempt < tries; attempt++) {
            int sq = nextSeq();
            write(0, frame(type, sq, payload));
            long end = System.currentTimeMillis() + timeoutMs;
            while (true) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) break;
                Reply r;
                try { r = q.poll(left, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { break; }
                if (r == null) break;
                if (r.type == (type | 0x80) && r.seq == sq) return r.payload;
            }
        }
        throw new IOException(Tr.t("le poste ne répond pas (Service → BT sur ON ?)"));
    }

    /**
     * Envoi de l'image, comme l'appli Android et tools/rd55_btsend.py : BEGIN (le poste efface
     * la place), les blocs DATA envoyes en avance sur leurs accuses (fenetre de 4), puis END
     * (le poste verifie l'image entiere contre le crc de BEGIN).
     */
    private void transfer(byte[] data, int format) {
        boolean sat = format == FORMAT_SAT;
        Listener l = listener;
        if (l == null) return;
        if (!connected) { l.onXfer("error", 0, 0, Tr.t("pas de liaison avec le poste")); return; }
        LinkedBlockingQueue<Reply> q = new LinkedBlockingQueue<>();
        xferQ = q;
        lending = true;
        try {
            byte[] h = askX(q, HELLO, null, 1500, 6);
            if (h.length < 12) throw new IOException(Tr.t("réponse du poste incomplète"));
            int maxData = u8(h, 1);
            long room = u32(h, 2);
            if (data.length > room)
                throw new IOException((sat ? Tr.t("table trop grande : ") : Tr.t("image trop grande : "))
                        + data.length / 1024 + Tr.t(" Ko pour ") + room / 1024 + Tr.t(" Ko dans le poste"));
            maxData = Math.max(16, Math.min(192, maxData));
            l.onXfer("begin", 0, data.length, "");
            int crc = pictureCrc(data);
            byte[] bp = cat(new byte[]{(byte) format}, cat(le32(data.length), le16(crc)));
            int st = u8(askX(q, BEGIN, bp, 30000, 2), 0);
            if (st != ST_OK) throw new IOException(sat ? satStatusText(st) : statusText(st));

            int acked = 0, sent = 0, silences = 0;
            long last = System.currentTimeMillis();
            while (acked < data.length) {
                if (xferAbort) {
                    send(ABORT, null);
                    throw new IOException(Tr.t("envoi abandonné"));
                }
                while (sent < data.length && sent - acked < 4 * maxData) {
                    int n = Math.min(maxData, data.length - sent);
                    byte[] blk = new byte[4 + n];
                    System.arraycopy(le32(sent), 0, blk, 0, 4);
                    System.arraycopy(data, sent, blk, 4, n);
                    write(0, frame(DATA, nextSeq(), blk));
                    sent += n;
                }
                Reply r;
                try { r = q.poll(200, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { r = null; }
                long now = System.currentTimeMillis();
                if (r == null) {
                    if (now - last > 2000) {        // silence : on repart de ce qui est sur
                        if (++silences > 8) throw new IOException(Tr.t("la liaison avec le poste est coupée"));
                        sent = acked;
                        last = now;
                    }
                    continue;
                }
                if (r.type != (DATA | 0x80) || r.payload.length < 5) continue;
                st = u8(r.payload, 0);
                int next = (int) u32(r.payload, 1);
                if (st != ST_OK && st != ST_BADREQ) throw new IOException(sat ? satStatusText(st) : statusText(st));
                if (next > acked) {
                    acked = next;
                    last = now;
                    silences = 0;
                    l.onXfer("progress", acked, data.length, "");
                } else if (st == ST_BADREQ && sent > next && now - last > 500) {
                    sent = next;                    // un bloc s'est perdu en route
                    last = now;
                }
            }
            q.clear();
            st = u8(askX(q, END, null, 30000, 2), 0);
            if (st != ST_OK) throw new IOException(sat ? satStatusText(st) : statusText(st));
            l.onXfer("done", data.length, data.length, "");
        } catch (Exception e) {
            l.onXfer("error", 0, 0, e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            xferQ = null;
            lending = false;
            send(MSGSTATE, null);
        }
    }
}
