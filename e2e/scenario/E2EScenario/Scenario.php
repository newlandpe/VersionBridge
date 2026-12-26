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
use pocketmine\entity\Location;
use pocketmine\entity\Zombie;
use pocketmine\event\Listener;
use pocketmine\event\player\PlayerJoinEvent;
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
			$blocks = [VanillaBlocks::OAK_STAIRS(), VanillaBlocks::OAK_FENCE(), VanillaBlocks::CHEST()];
			foreach($blocks as $i => $block){
				$world->setBlock($pos->add($i + 2, 0, 0), $block);
			}

			$zombie = new Zombie(Location::fromObject($pos->add(0, 0, 3), $world));
			$zombie->spawnToAll();

			$player->sendMessage("e2e");
			$player->sendTitle("e2e");
			$this->getLogger()->info("SCENARIO_DONE");
		}), 100);
	}
}
