// Headless client: joins through the proxy, stays online, records received packets.
package main

import (
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"os"
	"strings"
	"time"

	"github.com/sandertv/gophertunnel/minecraft"
	"github.com/sandertv/gophertunnel/minecraft/protocol"
	"github.com/sandertv/gophertunnel/minecraft/protocol/login"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:19132", "proxy address")
	want := flag.Int("protocol", 0, "expected protocol of this build")
	stay := flag.Duration("stay", 30*time.Second, "time to stay online")
	expect := flag.String("expect", "AddActor,UpdateBlock,InventorySlot|InventoryContent", "required packets")
	out := flag.String("out", "packets.json", "report file")
	flag.Parse()

	if *want != 0 && int(protocol.CurrentProtocol) != *want {
		log.Fatalf("library speaks protocol %d, expected %d", protocol.CurrentProtocol, *want)
	}

	var conn *minecraft.Conn
	var err error
	for i := 0; i < 6; i++ {
		conn, err = minecraft.Dialer{
			IdentityData: login.IdentityData{DisplayName: "CIBot"},
			// PocketMine rejects a login with an empty arm size or skin color.
			ClientData: login.ClientData{ArmSize: "wide", SkinColour: "#ffb37b62"},
		}.DialTimeout("raknet", *addr, 20*time.Second)
		if err == nil {
			break
		}
		log.Printf("dial attempt %d: %v", i+1, err)
		time.Sleep(5 * time.Second)
	}
	if err != nil {
		log.Fatalf("cannot connect: %v", err)
	}
	defer conn.Close()

	if err := conn.DoSpawnTimeout(60 * time.Second); err != nil {
		log.Fatalf("spawn failed: %v", err)
	}

	seen := map[string]int{}
	timer := time.After(*stay)
	type result struct {
		name string
		err  error
	}
	ch := make(chan result)
	go func() {
		for {
			pk, err := conn.ReadPacket()
			if err != nil {
				ch <- result{err: err}
				return
			}
			ch <- result{name: strings.TrimPrefix(fmt.Sprintf("%T", pk), "*packet.")}
		}
	}()
loop:
	for {
		select {
		case r := <-ch:
			if r.err != nil {
				log.Fatalf("disconnected: %v", r.err)
			}
			seen[r.name]++
		case <-timer:
			break loop
		}
	}

	data, _ := json.MarshalIndent(seen, "", "  ")
	if err := os.WriteFile(*out, data, 0o644); err != nil {
		log.Fatal(err)
	}

	var missing []string
	for _, group := range strings.Split(*expect, ",") {
		found := false
		for _, name := range strings.Split(group, "|") {
			found = found || seen[name] > 0
		}
		if !found {
			missing = append(missing, group)
		}
	}
	if len(missing) > 0 {
		log.Fatalf("packets never received: %v", missing)
	}
	log.Printf("OK: protocol %d, %d packet types", protocol.CurrentProtocol, len(seen))
}
