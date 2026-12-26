<?php

/**
 * @name E2EScenario
 * @version 1.0.0
 * @api 5.0.0
 * @main e2e\Scenario
 */

declare(strict_types=1);

namespace e2e;

use pocketmine\block\VanillaBlocks;
use pocketmine\block\inventory\ChestInventory;
use pocketmine\entity\Location;
use pocketmine\entity\Zombie;
use pocketmine\event\block\BlockBreakEvent;
use pocketmine\event\inventory\InventoryCloseEvent;
use pocketmine\event\Listener;
use pocketmine\event\player\PlayerDropItemEvent;
use pocketmine\event\player\PlayerChatEvent;
use pocketmine\event\player\PlayerJoinEvent;
use pocketmine\event\player\PlayerInteractEvent;
use pocketmine\item\VanillaItems;
use pocketmine\plugin\PluginBase;
use pocketmine\scheduler\ClosureTask;

class Scenario extends PluginBase implements Listener{
	protected function onEnable() : void{
		$this->getServer()->getPluginManager()->registerEvents($this, $this);
	}

	public function onJoin(PlayerJoinEvent $event) : void{
		$player = $event->getPlayer();
		$this->getScheduler()->scheduleDelayedTask(new ClosureTask(function() use ($player) : void{
			if(!$player->isConnected()){
				return;
			}
			$player->getInventory()->addItem(
				VanillaItems::DIAMOND_SWORD(),
				VanillaBlocks::OAK_STAIRS()->asItem()->setCount(16)
			);

			$pos = $player->getPosition()->floor();
			$world = $player->getWorld();
			$blocks = [VanillaBlocks::OAK_STAIRS(), VanillaBlocks::CHEST()];
			foreach($blocks as $i => $block){
				$world->setBlock($pos->add($i + 2, 0, 0), $block);
			}

			$zombie = new Zombie(Location::fromObject($pos->add(0, 0, 3), $world));
			$zombie->spawnToAll();

			// Chat leaves at once, but inventory slots are only synced on the next
			// session tick. Wait, so the bot holds the items before E2E_READY.
			$this->getScheduler()->scheduleDelayedTask(new ClosureTask(function() use ($player, $pos) : void{
				if(!$player->isConnected()){
					return;
				}
				$player->sendMessage("e2e");
				$breakPos = $pos->add(2, 0, 0);
				$player->sendMessage("E2E_READY " . $breakPos->getX() . " " . $breakPos->getY() . " " . $breakPos->getZ());
				$player->sendTitle("e2e");
				$this->getLogger()->info("SCENARIO_DONE");
			}), 20);
		}), 100);
	}

	public function onChat(PlayerChatEvent $event) : void{
		if(trim($event->getMessage()) !== "E2E_CHAT_PROBE"){
			return;
		}
		$this->getLogger()->info("E2E_CHAT_RECEIVED");
		$event->getPlayer()->sendMessage("E2E_CHAT_ACK");
	}

	public function onDrop(PlayerDropItemEvent $event) : void{
		if($event->getPlayer()->getName() !== "CIBot"){
			return;
		}
		$this->getLogger()->info("E2E_DROP_RECEIVED");
		$event->getPlayer()->sendMessage("E2E_DROP_ACK");
	}

	public function onBreak(BlockBreakEvent $event) : void{
		if($event->getPlayer()->getName() !== "CIBot"){
			return;
		}
		$this->getLogger()->info("E2E_BREAK_RECEIVED");
		$event->getPlayer()->sendMessage("E2E_BREAK_ACK");
	}

	public function onInteract(PlayerInteractEvent $event) : void{
		if($event->getPlayer()->getName() !== "CIBot" || $event->getBlock()->getName() !== "Chest"){
			return;
		}
		$this->getLogger()->info("E2E_CHEST_INTERACT");
		$event->getPlayer()->sendMessage("E2E_CHEST_ACK");
	}

	public function onInventoryClose(InventoryCloseEvent $event) : void{
		if($event->getPlayer()->getName() !== "CIBot" || !($event->getInventory() instanceof ChestInventory)){
			return;
		}
		$this->getLogger()->info("E2E_CHEST_CLOSED");
		$event->getPlayer()->sendMessage("E2E_CHEST_CLOSE_ACK");
	}
}
