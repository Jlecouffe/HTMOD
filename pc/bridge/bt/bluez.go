/*
 * HTMod Linux : BlueZ par D-Bus (org.bluez) — liste des appareils connus, découverte, et BLE GATT :
 *  - RT-660 : service 00001100-d102-11e1-9b23-00025b00a5a5, écriture 1101 (avec réponse),
 *    indications 1102 (une indication = un message), comme le pont Windows ;
 *  - RD-55 / RT-950 Pro : module WX_UART2BLE, service FFE0, données FFE1 (écriture sans réponse,
 *    par morceaux ; notifications -> canal 0), commande FF31 -> canal 4.
 * Un agent « Just Works » (NoInputNoOutput) est enregistré pour que l'appairage BLE passe sans fenêtre.
 */
package main

import (
	"bufio"
	"context"
	"fmt"
	"os"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/godbus/dbus/v5"
)

const (
	bzBus     = "org.bluez"
	ifAdapter = "org.bluez.Adapter1"
	ifDevice  = "org.bluez.Device1"
	ifChar    = "org.bluez.GattCharacteristic1"

	uuid660Service  = "00001100-d102-11e1-9b23-00025b00a5a5"
	uuid660Write    = "00001101-d102-11e1-9b23-00025b00a5a5"
	uuid660Indicate = "00001102-d102-11e1-9b23-00025b00a5a5"

	uuid950Service = "0000ffe0-0000-1000-8000-00805f9b34fb"
	uuid950Data    = "0000ffe1-0000-1000-8000-00805f9b34fb"
	uuid950Control = "0000ff31-0000-1000-8000-00805f9b34fb"
	rt950Name      = "WX_UART2BLE"
)

type managedObjects map[dbus.ObjectPath]map[string]map[string]dbus.Variant

func systemBus() (*dbus.Conn, error) {
	conn, err := dbus.SystemBus()
	if err != nil {
		return nil, fmt.Errorf("D-Bus système injoignable (BlueZ absent ?) : %v", err)
	}
	return conn, nil
}

func managed(conn *dbus.Conn) (managedObjects, error) {
	var objs managedObjects
	err := conn.Object(bzBus, "/").Call("org.freedesktop.DBus.ObjectManager.GetManagedObjects", 0).Store(&objs)
	if err != nil {
		return nil, fmt.Errorf("BlueZ injoignable : %v", err)
	}
	return objs, nil
}

func adapterPath(objs managedObjects) (dbus.ObjectPath, error) {
	var paths []string
	for p, ifs := range objs {
		if _, ok := ifs[ifAdapter]; ok {
			paths = append(paths, string(p))
		}
	}
	if len(paths) == 0 {
		return "", fmt.Errorf("aucun adaptateur Bluetooth (BlueZ)")
	}
	sort.Strings(paths)
	return dbus.ObjectPath(paths[0]), nil
}

func str(props map[string]dbus.Variant, key string) string {
	if v, ok := props[key]; ok {
		if s, ok := v.Value().(string); ok {
			return s
		}
	}
	return ""
}

func boolProp(props map[string]dbus.Variant, key string) bool {
	if v, ok := props[key]; ok {
		if b, ok := v.Value().(bool); ok {
			return b
		}
	}
	return false
}

func callT(obj dbus.BusObject, method string, timeout time.Duration, args ...interface{}) error {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	return obj.CallWithContext(ctx, method, 0, args...).Err
}

// ------------------------------------------------------------------ list / scan

func cmdList() (int, error) {
	conn, err := systemBus()
	if err != nil {
		return 1, err
	}
	objs, err := managed(conn)
	if err != nil {
		return 1, err
	}
	w := os.Stdout
	var lines []string
	for _, ifs := range objs {
		d, ok := ifs[ifDevice]
		if !ok {
			continue
		}
		if !boolProp(d, "Paired") && !boolProp(d, "Trusted") && !boolProp(d, "Connected") {
			continue // comme Windows : appareils appairés / mémorisés / connectés
		}
		name := str(d, "Alias")
		if name == "" {
			name = str(d, "Name")
		}
		lines = append(lines, formatMac(str(d, "Address"))+"\t"+name)
	}
	sort.Strings(lines)
	for _, l := range lines {
		fmt.Fprintln(w, l)
	}
	return 0, nil
}

func cmdScan() (int, error) {
	conn, err := systemBus()
	if err != nil {
		return 1, err
	}
	objs, err := managed(conn)
	if err != nil {
		return 1, err
	}
	adapter, err := adapterPath(objs)
	if err != nil {
		return 1, err
	}
	ad := conn.Object(bzBus, adapter)
	_ = callT(ad, ifAdapter+".StartDiscovery", 10*time.Second)
	time.Sleep(8 * time.Second)
	_ = callT(ad, ifAdapter+".StopDiscovery", 10*time.Second)
	objs, err = managed(conn)
	if err != nil {
		return 1, err
	}
	var lines []string
	for _, ifs := range objs {
		d, ok := ifs[ifDevice]
		if !ok {
			continue
		}
		mac := formatMac(str(d, "Address"))
		name := str(d, "Alias")
		if name == "" {
			name = str(d, "Name")
		}
		if name == "" {
			name = "BLE " + mac
		}
		lines = append(lines, mac+"\t"+name)
	}
	sort.Strings(lines)
	for _, l := range lines {
		fmt.Fprintln(os.Stdout, l)
	}
	return 0, nil
}

// ------------------------------------------------------------------ Agent d'appairage « Just Works »

type agent struct{}

func (agent) Release() *dbus.Error                                             { return nil }
func (agent) RequestPinCode(dev dbus.ObjectPath) (string, *dbus.Error)         { return "0000", nil }
func (agent) DisplayPinCode(dev dbus.ObjectPath, pin string) *dbus.Error       { return nil }
func (agent) RequestPasskey(dev dbus.ObjectPath) (uint32, *dbus.Error)         { return 0, nil }
func (agent) DisplayPasskey(dev dbus.ObjectPath, pk uint32, n uint16) *dbus.Error { return nil }
func (agent) RequestConfirmation(dev dbus.ObjectPath, pk uint32) *dbus.Error   { return nil }
func (agent) RequestAuthorization(dev dbus.ObjectPath) *dbus.Error             { return nil }
func (agent) AuthorizeService(dev dbus.ObjectPath, uuid string) *dbus.Error    { return nil }
func (agent) Cancel() *dbus.Error                                              { return nil }

func registerAgent(conn *dbus.Conn) {
	path := dbus.ObjectPath("/com/htmod/agent")
	if err := conn.Export(agent{}, path, "org.bluez.Agent1"); err != nil {
		return
	}
	am := conn.Object(bzBus, "/org/bluez")
	_ = callT(am, "org.bluez.AgentManager1.RegisterAgent", 5*time.Second, path, "NoInputNoOutput")
	_ = callT(am, "org.bluez.AgentManager1.RequestDefaultAgent", 5*time.Second, path)
}

// ------------------------------------------------------------------ Session GATT commune

type gatt struct {
	conn    *dbus.Conn
	adapter dbus.ObjectPath
	dev     dbus.ObjectPath
	notify  dbus.ObjectPath // caractéristique dont les notifications vont au canal 0
	sig     chan *dbus.Signal
	lostMu  sync.Mutex
	losing  bool
}

/** Trouve (au besoin par découverte) le chemin BlueZ de l'appareil d'adresse donnée. */
func findDevice(conn *dbus.Conn, adapter dbus.ObjectPath, mac string, wait time.Duration) (dbus.ObjectPath, error) {
	want := formatMac(mac)
	lookup := func() dbus.ObjectPath {
		objs, err := managed(conn)
		if err != nil {
			return ""
		}
		for p, ifs := range objs {
			if d, ok := ifs[ifDevice]; ok && formatMac(str(d, "Address")) == want {
				return p
			}
		}
		return ""
	}
	if p := lookup(); p != "" {
		return p, nil
	}
	ad := conn.Object(bzBus, adapter)
	_ = callT(ad, ifAdapter+".StartDiscovery", 10*time.Second)
	defer callT(ad, ifAdapter+".StopDiscovery", 10*time.Second)
	deadline := time.Now().Add(wait)
	for time.Now().Before(deadline) {
		time.Sleep(500 * time.Millisecond)
		if p := lookup(); p != "" {
			return p, nil
		}
	}
	return "", fmt.Errorf("appareil %s introuvable", want)
}

/** Connecte l'appareil et attend la résolution des services GATT. */
func (g *gatt) connectResolved() error {
	dev := g.conn.Object(bzBus, g.dev)
	var lastErr error
	for attempt := 0; attempt < 3; attempt++ {
		if err := callT(dev, ifDevice+".Connect", 30*time.Second); err != nil &&
			!strings.Contains(err.Error(), "Already") {
			lastErr = err
			time.Sleep(time.Second)
			continue
		}
		deadline := time.Now().Add(20 * time.Second)
		for time.Now().Before(deadline) {
			if v, err := dev.GetProperty(ifDevice + ".ServicesResolved"); err == nil {
				if b, ok := v.Value().(bool); ok && b {
					_ = dev.SetProperty(ifDevice+".Trusted", dbus.MakeVariant(true)) // reconnexions plus fiables
					return nil
				}
			}
			time.Sleep(300 * time.Millisecond)
		}
		lastErr = fmt.Errorf("services GATT non résolus")
	}
	return lastErr
}

/** Cherche sous l'appareil la caractéristique GATT d'UUID donné. */
func (g *gatt) findChar(uuid string) dbus.ObjectPath {
	objs, err := managed(g.conn)
	if err != nil {
		return ""
	}
	prefix := string(g.dev) + "/"
	for p, ifs := range objs {
		c, ok := ifs[ifChar]
		if !ok || !strings.HasPrefix(string(p), prefix) {
			continue
		}
		if strings.EqualFold(str(c, "UUID"), uuid) {
			return p
		}
	}
	return ""
}

/** Abonne aux signaux D-Bus, pompe : notifications -> canal 0, coupure -> reconnexion ou sortie. */
func (g *gatt) pump() error {
	if err := g.conn.AddMatchSignal(
		dbus.WithMatchInterface("org.freedesktop.DBus.Properties"),
		dbus.WithMatchMember("PropertiesChanged")); err != nil {
		return err
	}
	g.sig = make(chan *dbus.Signal, 256)
	g.conn.Signal(g.sig)
	go func() {
		for s := range g.sig {
			if len(s.Body) < 2 {
				continue
			}
			iface, _ := s.Body[0].(string)
			props, _ := s.Body[1].(map[string]dbus.Variant)
			if props == nil {
				continue
			}
			switch {
			case s.Path == g.notify && iface == ifChar:
				if v, ok := props["Value"]; ok {
					if b, ok := v.Value().([]byte); ok && len(b) > 0 {
						writeFrame(0, b)
					}
				}
			case s.Path == g.dev && iface == ifDevice:
				if v, ok := props["Connected"]; ok {
					if b, ok := v.Value().(bool); ok && !b {
						go g.lost()
					}
				}
			}
		}
	}()
	return nil
}

/** Lien coupé : on tente la reconnexion ~20 s (comme la session maintenue de Windows), sinon on quitte. */
func (g *gatt) lost() {
	g.lostMu.Lock()
	if g.losing {
		g.lostMu.Unlock()
		return
	}
	g.losing = true
	g.lostMu.Unlock()
	defer func() { g.lostMu.Lock(); g.losing = false; g.lostMu.Unlock() }()

	dev := g.conn.Object(bzBus, g.dev)
	for i := 0; i < 10; i++ {
		time.Sleep(2 * time.Second)
		if v, err := dev.GetProperty(ifDevice + ".Connected"); err == nil {
			if b, ok := v.Value().(bool); ok && b {
				g.startNotify() // réabonnement après le retour du lien
				return
			}
		}
		_ = callT(dev, ifDevice+".Connect", 10*time.Second)
	}
	event("closed 0")
	os.Exit(0)
}

func (g *gatt) startNotify() {
	ch := g.conn.Object(bzBus, g.notify)
	var err error
	for i := 0; i < 5; i++ {
		if err = callT(ch, ifChar+".StartNotify", 10*time.Second); err == nil ||
			strings.Contains(err.Error(), "already") || strings.Contains(err.Error(), "Already") {
			return
		}
		time.Sleep(time.Second)
	}
	event("info abonnement aux notifications : %v", err)
}

func (g *gatt) writeValue(char dbus.ObjectPath, data []byte, mode string, timeout time.Duration) error {
	opts := map[string]dbus.Variant{"type": dbus.MakeVariant(mode)}
	return callT(g.conn.Object(bzBus, char), ifChar+".WriteValue", timeout, data, opts)
}

func (g *gatt) close() {
	_ = callT(g.conn.Object(bzBus, g.dev), ifDevice+".Disconnect", 5*time.Second)
}

// ------------------------------------------------------------------ RT-660 en BLE (repli de connect)

type ble660 struct {
	g      *gatt
	write  dbus.ObjectPath
	wmu    sync.Mutex
	paired bool
}

/** Ouvre le service de commandes BLE du RT-660 ; (nil, raison) si absent ou injoignable. */
func openBle660(mac string) (*ble660, string) {
	conn, err := systemBus()
	if err != nil {
		return nil, err.Error()
	}
	registerAgent(conn)
	objs, err := managed(conn)
	if err != nil {
		return nil, err.Error()
	}
	adapter, err := adapterPath(objs)
	if err != nil {
		return nil, err.Error()
	}
	dev, err := findDevice(conn, adapter, mac, 12*time.Second)
	if err != nil {
		return nil, err.Error()
	}
	g := &gatt{conn: conn, adapter: adapter, dev: dev}
	if err := g.connectResolved(); err != nil {
		return nil, err.Error()
	}
	w := g.findChar(uuid660Write)
	ind := g.findChar(uuid660Indicate)
	if w == "" || ind == "" {
		return nil, "service BLE absent (caractéristiques 1101/1102 introuvables)"
	}
	g.notify = ind
	if err := g.pump(); err != nil {
		return nil, err.Error()
	}
	g.startNotify()
	return &ble660{g: g, write: w}, ""
}

/** Écriture avec réponse ; si le poste exige un lien chiffré, appairage BLE puis nouvel essai. */
func (b *ble660) send(data []byte) {
	b.wmu.Lock()
	defer b.wmu.Unlock()
	last := ""
	for attempt := 0; attempt < 8; attempt++ {
		err := b.g.writeValue(b.write, data, "request", 10*time.Second)
		if err == nil {
			return
		}
		last = err.Error()
		if !b.paired && (strings.Contains(last, "NotPaired") || strings.Contains(last, "NotPermitted") ||
			strings.Contains(last, "NotAuthorized") || strings.Contains(last, "Permission")) {
			b.paired = true
			event("info le poste exige un lien chiffré : appairage BLE")
			dev := b.g.conn.Object(bzBus, b.g.dev)
			if err := callT(dev, ifDevice+".Pair", 60*time.Second); err != nil &&
				!strings.Contains(err.Error(), "Already") {
				event("info appairage BLE : %v", err)
			} else {
				event("info appairage BLE : réussi")
			}
			b.g.startNotify()
			continue
		}
		time.Sleep(700 * time.Millisecond)
	}
	event("error envoi BLE : %s", last)
}

func (b *ble660) close() { b.g.close() }

// ------------------------------------------------------------------ RD-55 / RT-950 Pro (WX_UART2BLE)

func cmdRt950(mac string) int {
	conn, err := systemBus()
	if err != nil {
		event("error %v", err)
		return 1
	}
	registerAgent(conn)
	objs, err := managed(conn)
	if err != nil {
		event("error %v", err)
		return 1
	}
	adapter, err := adapterPath(objs)
	if err != nil {
		event("error %v", err)
		return 1
	}

	var dev dbus.ObjectPath
	if mac != "" {
		dev, err = findDevice(conn, adapter, mac, 15*time.Second)
		if err != nil {
			event("error %v", err)
			return 1
		}
	} else {
		event("info recherche du module %s...", rt950Name)
		dev, mac = findRt950(conn, adapter, 15*time.Second)
		if dev == "" {
			event("error poste introuvable : Service -> BT -> ON, et aucun autre appareil connecté au module ?")
			return 1
		}
	}

	g := &gatt{conn: conn, adapter: adapter, dev: dev}
	if err := g.connectResolved(); err != nil {
		event("error connexion : %v", err)
		return 1
	}
	data := g.findChar(uuid950Data)
	if data == "" {
		event("error ce n'est pas le module du poste (caractéristique FFE1 absente)")
		return 1
	}
	control := g.findChar(uuid950Control) // RT-950 seulement ; absente sur le RD-55
	g.notify = data
	if err := g.pump(); err != nil {
		event("error signaux D-Bus : %v", err)
		return 1
	}
	g.startNotify()

	// le module perd les écritures de 240 octets et plus : 202 au plus, taille éprouvée
	chunk := 20
	if v, err := conn.Object(bzBus, data).GetProperty(ifChar + ".MTU"); err == nil {
		if m, ok := v.Value().(uint16); ok && int(m)-3 > chunk {
			chunk = int(m) - 3
			if chunk > 202 {
				chunk = 202
			}
		}
	}
	ctl := ""
	if control != "" {
		ctl = " ctl"
	}
	event("connected 0 rt950 %d %s%s", chunk, formatMac(mac), ctl)

	// Trames reçues sur stdin : canal 0 -> FFE1 par morceaux (sans réponse) ; canal 4 -> FF31 (avec réponse).
	in := bufio.NewReaderSize(os.Stdin, 1<<16)
	for {
		ch, payload, err := readFrame(in)
		if err != nil {
			break
		}
		switch {
		case ch == 0:
			for off := 0; off < len(payload); off += chunk {
				end := off + chunk
				if end > len(payload) {
					end = len(payload)
				}
				var werr error
				for attempt := 0; attempt < 3; attempt++ {
					if werr = g.writeValue(data, payload[off:end], "command", 5*time.Second); werr == nil {
						break
					}
					time.Sleep(30 * time.Millisecond) // file d'écriture pleine : on laisse passer un intervalle
				}
				if werr != nil {
					event("error ecriture FFE1 : %v", werr)
				}
			}
		case ch == 4 && control != "":
			if err := g.writeValue(control, payload, "request", 5*time.Second); err == nil {
				event("info controle ecrit")
			} else {
				event("error controle : %v", err)
			}
		case ch == 4:
			event("info pas de caracteristique de commande (RD-55)")
		}
	}
	g.close()
	return 0
}

/** Trouve le module WX_UART2BLE par son annonce : nom, service FFE0, ou nom dans les données constructeur. */
func findRt950(conn *dbus.Conn, adapter dbus.ObjectPath, wait time.Duration) (dbus.ObjectPath, string) {
	match := func(d map[string]dbus.Variant) bool {
		if str(d, "Name") == rt950Name || str(d, "Alias") == rt950Name {
			return true
		}
		if v, ok := d["UUIDs"]; ok {
			if uuids, ok := v.Value().([]string); ok {
				for _, u := range uuids {
					if strings.EqualFold(u, uuid950Service) {
						return true
					}
				}
			}
		}
		if v, ok := d["ManufacturerData"]; ok {
			if md, ok := v.Value().(map[uint16]dbus.Variant); ok {
				for _, mv := range md {
					if b, ok := mv.Value().([]byte); ok && strings.Contains(string(b), rt950Name) {
						return true
					}
				}
			}
		}
		return false
	}
	lookup := func() (dbus.ObjectPath, string) {
		objs, err := managed(conn)
		if err != nil {
			return "", ""
		}
		for p, ifs := range objs {
			if d, ok := ifs[ifDevice]; ok && match(d) {
				return p, str(d, "Address")
			}
		}
		return "", ""
	}
	if p, a := lookup(); p != "" {
		return p, a
	}
	ad := conn.Object(bzBus, adapter)
	_ = callT(ad, ifAdapter+".StartDiscovery", 10*time.Second)
	defer callT(ad, ifAdapter+".StopDiscovery", 10*time.Second)
	deadline := time.Now().Add(wait)
	for time.Now().Before(deadline) {
		time.Sleep(500 * time.Millisecond)
		if p, a := lookup(); p != "" {
			return p, a
		}
	}
	return "", ""
}
