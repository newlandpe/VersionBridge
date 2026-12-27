// Headless client: joins through the proxy, stays online, records received packets.
package main

import (
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"os"
	"reflect"
	"strconv"
	"strings"
	"time"
	"unsafe"

	"github.com/go-gl/mathgl/mgl32"
	"github.com/sandertv/gophertunnel/minecraft"
	"github.com/sandertv/gophertunnel/minecraft/protocol"
	"github.com/sandertv/gophertunnel/minecraft/protocol/login"
	"github.com/sandertv/gophertunnel/minecraft/protocol/packet"
)

const chatProbe = "E2E_CHAT_PROBE"
const chatAck = "E2E_CHAT_ACK"
const scenarioReady = "E2E_READY"
const dropAck = "E2E_DROP_ACK"
const breakAck = "E2E_BREAK_ACK"
const chestAck = "E2E_CHEST_ACK"
const chestCloseAck = "E2E_CHEST_CLOSE_ACK"

func main() {
	addr := flag.String("addr", "127.0.0.1:19132", "proxy address")
	want := flag.Int("protocol", 0, "expected protocol of this build")
	stay := flag.Duration("stay", 30*time.Second, "time to stay online")
	expect := flag.String("expect", "LevelChunk,InventoryContent", "required packets")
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
		name   string
		packet packet.Packet
		err    error
	}
	ch := make(chan result, 1)
	go func() {
		for {
			pk, err := conn.ReadPacket()
			if err != nil {
				ch <- result{err: err}
				return
			}
			ch <- result{name: strings.TrimPrefix(fmt.Sprintf("%T", pk), "*packet."), packet: pk}
		}
	}()
	if err := conn.WritePacket(&packet.Text{
		TextType:   packet.TextTypeChat,
		SourceName: "CIBot",
		Message:    chatProbe,
	}); err != nil {
		log.Fatalf("send chat probe: %v", err)
	}
	if err := conn.Flush(); err != nil {
		log.Fatalf("flush chat probe: %v", err)
	}

	chatAcknowledged := false
	dropSent := false
	dropAcknowledged := false
	var inventory []protocol.ItemInstance
	breakSent := false
	breakAcknowledged := false
	chestSent := false
	chestAcknowledged := false
	chestCloseSent := false
	chestClosed := false
loop:
	for {
		select {
		case r := <-ch:
			if r.err != nil {
				log.Fatalf("disconnected: %v", r.err)
			}
			seen[r.name]++
			if content, ok := r.packet.(*packet.InventoryContent); ok && content.WindowID == protocol.WindowIDInventory {
				inventory = content.Content
			}
			if slot, ok := r.packet.(*packet.InventorySlot); ok && slot.WindowID == protocol.WindowIDInventory {
				if len(inventory) <= int(slot.Slot) {
					inventory = append(inventory, make([]protocol.ItemInstance, int(slot.Slot)+1-len(inventory))...)
				}
				inventory[slot.Slot] = slot.NewItem
			}
			if opened, ok := r.packet.(*packet.ContainerOpen); ok && !chestCloseSent {
				if err := conn.WritePacket(&packet.ContainerClose{WindowID: opened.WindowID}); err != nil {
					log.Fatalf("send chest close: %v", err)
				}
				if err := conn.Flush(); err != nil {
					log.Fatalf("flush chest close: %v", err)
				}
				chestCloseSent = true
			}
			if text, ok := r.packet.(*packet.Text); ok {
				log.Printf("received text packet type=%d source=%q message=%q parameters=%q", text.TextType, text.SourceName, text.Message, text.Parameters)
				fullText := text.Message + " " + strings.Join(text.Parameters, " ")
				if strings.Contains(fullText, chatAck) {
					chatAcknowledged = true
				}
				if strings.Contains(fullText, scenarioReady) && !dropSent {
					if conn.GameData().EntityRuntimeID == 0 {
						log.Fatal("server supplied no player runtime ID for drop test")
					}
					slot, item, ok := firstNonEmptyItem(inventory)
					if !ok {
						log.Fatal("server supplied no inventory item for drop test")
					}
					dropped := item
					dropped.Stack.Count = 1
					remaining := item
					remaining.Stack.Count--
					if remaining.Stack.Count == 0 {
						remaining = protocol.ItemInstance{}
					}
					drop := &packet.InventoryTransaction{
						TransactionData: &protocol.NormalTransactionData{},
						Actions: []protocol.InventoryAction{
							{
								SourceType:    protocol.InventoryActionSourceContainer,
								InventorySlot: uint32(slot),
								OldItem:       item,
								NewItem:       remaining,
							},
							{
								SourceType:    protocol.InventoryActionSourceWorld,
								InventorySlot: 0,
								NewItem:       dropped,
							},
						},
					}
					// WindowID is a plain integer in older releases and Optional in newer
					// ones, so it cannot be written in the literal above.
					setPresent(fieldOf(drop, "Actions", 0, "WindowID"))
					// A world action must carry its source flags, even when they are zero.
					setPresent(fieldOf(drop, "Actions", 1, "SourceFlags"))
					if err := conn.WritePacket(drop); err != nil {
						log.Fatalf("send drop action: %v", err)
					}
					if err := conn.Flush(); err != nil {
						log.Fatalf("flush drop action: %v", err)
					}
					dropSent = true
				}
				if strings.Contains(fullText, scenarioReady) && !breakSent {
					pos, ok := parseBlockPosition(fullText)
					if !ok {
						log.Fatalf("invalid scenario block position in %q", text.Message)
					}
					if err := conn.WritePacket(&packet.PlayerAction{
						EntityRuntimeID: conn.GameData().EntityRuntimeID,
						ActionType:      protocol.PlayerActionPredictDestroyBlock,
						BlockPosition:   pos,
						BlockFace:       1,
					}); err != nil {
						log.Fatalf("send block break action: %v", err)
					}
					if err := conn.Flush(); err != nil {
						log.Fatalf("flush block break action: %v", err)
					}
					breakSent = true
				}
				if strings.Contains(fullText, scenarioReady) && !chestSent {
					breakPos, ok := parseBlockPosition(fullText)
					if !ok {
						log.Fatalf("invalid scenario chest position in %q", text.Message)
					}
					chestPos := breakPos
					chestPos[0]++
					data := &protocol.UseItemTransactionData{
						ActionType:    0, // UseItemActionClickBlock.
						BlockPosition: chestPos,
						BlockFace:     1,
						// Slot 8 is empty in the scenario inventory. The zero-value
						// HeldItem represents that empty slot, avoiding a fabricated
						// item stack in the transaction.
						HotBarSlot:      8,
						Position:        conn.GameData().PlayerPosition,
						ClickedPosition: mgl32.Vec3{0.5, 0.5, 0.5},
					}
					if err := conn.WritePacket(&packet.InventoryTransaction{TransactionData: data}); err != nil {
						log.Fatalf("send chest interaction: %v", err)
					}
					if err := conn.Flush(); err != nil {
						log.Fatalf("flush chest interaction: %v", err)
					}
					chestSent = true
				}
				if strings.Contains(fullText, dropAck) {
					dropAcknowledged = true
				}
				if strings.Contains(fullText, breakAck) {
					breakAcknowledged = true
				}
				if strings.Contains(fullText, chestAck) {
					chestAcknowledged = true
				}
				if strings.Contains(fullText, chestCloseAck) {
					chestClosed = true
				}
			}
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
	if !chatAcknowledged {
		log.Fatalf("server did not acknowledge chat probe %q", chatProbe)
	}
	if !dropSent || !dropAcknowledged {
		log.Fatalf("drop action was not confirmed by the server (sent=%t, acknowledged=%t)", dropSent, dropAcknowledged)
	}
	if !breakSent || !breakAcknowledged {
		log.Fatalf("block break was not confirmed by the server (sent=%t, acknowledged=%t)", breakSent, breakAcknowledged)
	}
	if !chestSent || !chestAcknowledged || seen["ContainerOpen"] == 0 || !chestCloseSent || !chestClosed {
		log.Fatalf("chest interaction did not complete (sent=%t, serverAck=%t, openPackets=%d, closeSent=%t, closeAck=%t)",
			chestSent, chestAcknowledged, seen["ContainerOpen"], chestCloseSent, chestClosed)
	}
	log.Printf("OK: protocol %d, %d packet types", protocol.CurrentProtocol, len(seen))
}

func parseBlockPosition(message string) (protocol.BlockPos, bool) {
	fields := strings.Fields(message)
	if len(fields) != 4 || fields[0] != scenarioReady {
		return protocol.BlockPos{}, false
	}
	var pos protocol.BlockPos
	for i := range pos {
		value, err := strconv.ParseInt(fields[i+1], 10, 32)
		if err != nil {
			return protocol.BlockPos{}, false
		}
		pos[i] = int32(value)
	}
	return pos, true
}

func firstNonEmptyItem(items []protocol.ItemInstance) (int, protocol.ItemInstance, bool) {
	for slot, item := range items {
		if item.Stack.Count > 0 {
			return slot, item, true
		}
	}
	return 0, protocol.ItemInstance{}, false
}

// fieldOf returns a field of one element of a slice that may itself be wrapped
// in an Optional.
func fieldOf(packet any, slice string, index int, field string) reflect.Value {
	v := reflect.ValueOf(packet).Elem().FieldByName(slice)
	if v.Kind() == reflect.Struct {
		setPresent(v)
		v = exposed(v.FieldByName("val"))
	}
	return v.Index(index).FieldByName(field)
}

// setPresent marks an Optional as holding its value. Plain values are unchanged.
func setPresent(v reflect.Value) {
	if v.Kind() == reflect.Struct {
		exposed(v.FieldByName("set")).SetBool(true)
	}
}

func exposed(v reflect.Value) reflect.Value {
	return reflect.NewAt(v.Type(), unsafe.Pointer(v.UnsafeAddr())).Elem()
}
