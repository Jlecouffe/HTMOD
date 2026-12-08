/*
 * HTMod Linux : pont Bluetooth entre le poste (Benshi / Vero / BTech / Radtel, RD-55 / RT-950) et
 * l'appli Java — l'équivalent de btbridge.exe (Windows, C#/WinRT), même protocole exactement :
 *
 *   btbridge list                  -> une ligne « MAC<TAB>nom » par appareil connu de BlueZ
 *   btbridge scan                  -> découverte ~8 s, une ligne « MAC<TAB>nom » par appareil vu
 *   btbridge connect AA:BB:...     -> relais binaire sur stdin/stdout (RFCOMM, BLE en repli)
 *   btbridge ports                 -> une ligne par port série (TNC KISS) : /dev/ttyUSB*, /dev/ttyACM*
 *   btbridge serial /dev/ttyUSB0 9600 -> relais du port série sur le canal 3
 *   btbridge rt950 [MAC]           -> RD-55 / RT-950 Pro : pont série BLE WX_UART2BLE (FFE0/FFE1/FF31)
 *
 * Trames (dans les deux sens) : [canal:1][longueur:4, gros-boutien][données].
 * Canal 0 = commandes (GAIA RFCOMM ou BLE), 1 = audio RFCOMM (SBC), 2 = événements texte (sortie
 * seulement : « connected 0 gaia », « connected 0 ble », « connected 0 rt950 <taille> <MAC> [ctl] »,
 * « connected 1 », « closed N », « error ... », « info ... »), 3 = série, 4 = commande FF31 du module.
 *
 * Bluetooth classique : sockets RFCOMM du noyau (l'appairage se fait avec l'outil Bluetooth du
 * bureau, comme sous Windows). BLE : BlueZ par D-Bus (org.bluez), avec un agent « Just Works ».
 */
package main

import (
	"bufio"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"golang.org/x/sys/unix"
)

const maxFrame = 1 << 20

var outMu sync.Mutex

func writeFrame(ch byte, data []byte) {
	outMu.Lock()
	defer outMu.Unlock()
	hdr := [5]byte{ch, byte(len(data) >> 24), byte(len(data) >> 16), byte(len(data) >> 8), byte(len(data))}
	if _, err := os.Stdout.Write(hdr[:]); err != nil {
		os.Exit(0) // tube fermé : l'appli Java s'est arrêtée
	}
	if _, err := os.Stdout.Write(data); err != nil {
		os.Exit(0)
	}
}

func event(format string, a ...interface{}) {
	writeFrame(2, []byte(fmt.Sprintf(format, a...)))
}

func readFrame(r *bufio.Reader) (byte, []byte, error) {
	var hdr [5]byte
	if _, err := io.ReadFull(r, hdr[:]); err != nil {
		return 0, nil, err
	}
	n := int(hdr[1])<<24 | int(hdr[2])<<16 | int(hdr[3])<<8 | int(hdr[4])
	if n < 0 || n > maxFrame {
		return 0, nil, fmt.Errorf("longueur de trame invalide")
	}
	data := make([]byte, n)
	if _, err := io.ReadFull(r, data); err != nil {
		return 0, nil, err
	}
	return hdr[0], data, nil
}

func main() {
	args := os.Args[1:]
	var code int
	var err error
	switch {
	case len(args) >= 1 && args[0] == "list":
		code, err = cmdList()
	case len(args) >= 1 && (args[0] == "scan" || args[0] == "blescan"):
		code, err = cmdScan()
	case len(args) >= 2 && args[0] == "connect":
		code = cmdConnect(args[1])
	case len(args) >= 1 && args[0] == "rt950":
		mac := ""
		if len(args) >= 2 {
			mac = args[1]
		}
		code = cmdRt950(mac)
	case len(args) >= 1 && args[0] == "ports":
		code, err = cmdPorts()
	case len(args) >= 3 && args[0] == "serial":
		code = cmdSerial(args[1], args[2])
	case len(args) >= 2 && args[0] == "firewall":
		code = 0 // rien à faire sous Linux (pas de pare-feu à ouvrir pour un service local)
	default:
		fmt.Fprintln(os.Stderr, "usage : btbridge list | scan | connect AA:BB:CC:DD:EE:FF | rt950 [MAC]"+
			" | ports | serial /dev/ttyUSB0 9600")
		os.Exit(2)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, err.Error())
		if code == 0 {
			code = 1
		}
	}
	os.Exit(code)
}

// ------------------------------------------------------------------ Connexion au poste (connect)

func cmdConnect(mac string) int {
	sppWhy := "désactivé"
	fd0 := -1
	if os.Getenv("HTMOD_FORCEBLE") != "1" {
		// Canal de commandes en Bluetooth classique (SPP = canal RFCOMM 1, trames GAIA), comme Windows.
		f, err := rfcommDial(mac, 1, 20*time.Second)
		if err == nil {
			fd0 = f
		} else {
			sppWhy = err.Error()
		}
	}
	var ble *ble660
	if fd0 >= 0 {
		event("connected 0 gaia")
		go sockReader(0, fd0)
	} else {
		event("info Bluetooth classique indisponible (%s), essai en BLE", sppWhy)
		b, why := openBle660(mac)
		if b == nil {
			event("error canal commandes : classique : %s ; BLE : %s", sppWhy, why)
			return 1
		}
		ble = b
		event("connected 0 ble")
	}

	// Canal audio : recherche SDP peu fiable sur ces postes, on sonde les canaux RFCOMM (1 = SPP).
	fd1 := -1
	if os.Getenv("HTMOD_NOAUDIO") != "1" {
		for attempt := 1; attempt <= 3 && fd1 < 0; attempt++ {
			var last error
			for ch := uint8(2); ch <= 12 && fd1 < 0; ch++ {
				f, err := rfcommDial(mac, ch, 5*time.Second)
				if err == nil {
					fd1 = f
				} else {
					last = err
				}
			}
			if fd1 < 0 {
				event("error canal audio (essai %d/3) : %v", attempt, last)
				time.Sleep(700 * time.Millisecond)
			}
		}
	}
	if fd1 >= 0 {
		event("connected 1")
		go sockReader(1, fd1)
	}

	// Boucle d'écriture : trames reçues sur stdin -> socket ou caractéristique BLE.
	in := bufio.NewReaderSize(os.Stdin, 1<<16)
	for {
		ch, data, err := readFrame(in)
		if err != nil {
			break // stdin fermé : l'appli Java s'est arrêtée
		}
		switch {
		case ch == 0 && ble != nil:
			ble.send(data)
		case ch == 0 && fd0 >= 0:
			if err := writeAll(fd0, data); err != nil {
				event("error envoi canal 0 : %v", err)
			}
		case ch == 1 && fd1 >= 0:
			if err := writeAll(fd1, data); err != nil {
				event("error envoi canal 1 : %v", err)
			}
		}
	}
	if fd0 >= 0 {
		unix.Close(fd0)
	}
	if fd1 >= 0 {
		unix.Close(fd1)
	}
	if ble != nil {
		ble.close()
	}
	return 0
}

/** Octets reçus d'un socket RFCOMM -> trames vers l'appli ; « closed N » à la coupure. */
func sockReader(ch byte, fd int) {
	buf := make([]byte, 4096)
	for {
		n, err := unix.Read(fd, buf)
		if n <= 0 || err != nil {
			break
		}
		writeFrame(ch, buf[:n])
	}
	event("closed %d", ch)
	if ch == 0 {
		os.Exit(0) // sans canal de commandes, plus rien à faire
	}
}

func writeAll(fd int, data []byte) error {
	for off := 0; off < len(data); {
		n, err := unix.Write(fd, data[off:])
		if err != nil {
			return err
		}
		off += n
	}
	return nil
}

// ------------------------------------------------------------------ Ports série (TNC KISS)

func cmdPorts() (int, error) {
	var names []string
	for _, pat := range []string{"/dev/ttyUSB*", "/dev/ttyACM*", "/dev/rfcomm*"} {
		m, _ := filepath.Glob(pat)
		names = append(names, m...)
	}
	sort.Strings(names)
	w := bufio.NewWriter(os.Stdout)
	for _, n := range names {
		fmt.Fprintln(w, n)
	}
	w.Flush()
	return 0, nil
}

var baudFlags = map[int]uint32{
	1200: unix.B1200, 2400: unix.B2400, 4800: unix.B4800, 9600: unix.B9600,
	19200: unix.B19200, 38400: unix.B38400, 57600: unix.B57600,
	115200: unix.B115200, 230400: unix.B230400,
}

/** Relais d'un port série (8N1, sans contrôle de flux, DTR/RTS actifs) : octets reçus -> canal 3,
 *  trames canal 3 sur stdin -> port. Mêmes événements que le pont Windows. */
func cmdSerial(port, baudStr string) int {
	baud, _ := strconv.Atoi(baudStr)
	spd, ok := baudFlags[baud]
	if !ok {
		spd = unix.B9600
		baud = 9600
	}
	fd, err := unix.Open(port, unix.O_RDWR|unix.O_NOCTTY|unix.O_CLOEXEC, 0)
	if err != nil {
		event("error serial %s : %v", port, err)
		return 1
	}
	t := unix.Termios{
		Cflag:  unix.CS8 | unix.CREAD | unix.CLOCAL | spd,
		Ispeed: spd,
		Ospeed: spd,
	}
	t.Cc[unix.VMIN] = 1
	t.Cc[unix.VTIME] = 0
	if err := unix.IoctlSetTermios(fd, unix.TCSETS, &t); err != nil {
		event("error serial %s : %v", port, err)
		unix.Close(fd)
		return 1
	}
	_ = unix.IoctlSetPointerInt(fd, unix.TIOCMBIS, unix.TIOCM_DTR|unix.TIOCM_RTS)
	event("connected serial %s %d", port, baud)

	go func() {
		buf := make([]byte, 4096)
		for {
			n, err := unix.Read(fd, buf)
			if n <= 0 || err != nil {
				break
			}
			writeFrame(3, buf[:n])
		}
		event("closed serial")
		os.Exit(0)
	}()

	in := bufio.NewReaderSize(os.Stdin, 1<<16)
	for {
		ch, data, err := readFrame(in)
		if err != nil {
			break
		}
		if ch != 3 {
			continue
		}
		if err := writeAll(fd, data); err != nil {
			event("error serial envoi : %v", err)
		}
	}
	unix.Close(fd)
	return 0
}

// ------------------------------------------------------------------ Adresses

func parseMac(s string) ([6]byte, error) {
	var b [6]byte
	hex := strings.NewReplacer(":", "", "-", "").Replace(strings.TrimSpace(s))
	if len(hex) != 12 {
		return b, fmt.Errorf("adresse Bluetooth invalide : %s", s)
	}
	for i := 0; i < 6; i++ {
		v, err := strconv.ParseUint(hex[2*i:2*i+2], 16, 8)
		if err != nil {
			return b, fmt.Errorf("adresse Bluetooth invalide : %s", s)
		}
		b[5-i] = byte(v) // bdaddr_t du noyau : petit-boutien
	}
	return b, nil
}

func formatMac(s string) string {
	hex := strings.ToUpper(strings.NewReplacer(":", "", "-", "").Replace(strings.TrimSpace(s)))
	if len(hex) != 12 {
		return strings.ToUpper(s)
	}
	parts := make([]string, 6)
	for i := 0; i < 6; i++ {
		parts[i] = hex[2*i : 2*i+2]
	}
	return strings.Join(parts, ":")
}
