import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { readFileSync, readdirSync } from 'node:fs';
import { isAbsolute, join } from 'node:path';
import { expect, poll, test, waitUntil } from '@drownek/plugwright';

const costItem = 'tripwire_hook';
const rewardItem = 'amethyst_shard';
const fullStorage = 36 * 64;
const offHandWindowSlot = 45;
const offHandInventorySlot = 40;

function itemCount(player, name) {
  return player.bot.inventory.items().filter(item => item.name === name)
    .reduce((count, item) => count + item.count, 0);
}

function crateKeyId(item) {
  const customData = item?.componentMap?.get('custom_data')?.data?.value;
  return customData?.PublicBukkitValues?.value?.['excellentcrates:crate_key.id']?.value;
}

async function consoleCommands(server, player, ...commands) {
  const marker = randomUUID();
  const since = player.getMessageBufferIndex();
  for (const command of commands) server.execute(command);
  server.execute(`minecraft:tellraw ${player.username} ${JSON.stringify({ text: marker })}`);
  await expect(player).toHaveReceivedMessage(marker, { since });
}

function openingReader(serverDir) {
  const dir = join(serverDir, 'plugins', 'ArcExcellentCrates', 'openings');
  const existing = new Set(readdirSync(dir));
  return () => {
    const records = readdirSync(dir).filter(name => name.endsWith('.json') && !existing.has(name));
    assert.ok(records.length <= 1, `Expected one new opening, found ${records.join(', ')}`);
    return records.length === 0 ? undefined : JSON.parse(readFileSync(join(dir, records[0]), 'utf8'));
  };
}

function changedSlots(witness) {
  const slots = [];
  for (const [slot, item] of witness.before.entries()) {
    if (item !== witness.after[slot]) slots.push(slot);
  }
  return slots;
}

async function verifyAnchorProtection(player, visitor, anchor, control, signal) {
  await visitor.setGameMode('creative');
  await visitor.bot.dig(visitor.bot.blockAt(control), true, 'raycast');
  await waitUntil(() => player.bot.blockAt(control)?.name === 'air', {
    signal, message: 'A Creative visitor must be able to break the unregistered control chest',
  });

  await visitor.bot.dig(visitor.bot.blockAt(anchor), true, 'raycast');
  await waitUntil(() => {
    const window = visitor.bot.currentWindow;
    return window?.slots.slice(0, window.inventoryStart).some(item => item?.name === rewardItem);
  }, { signal, message: 'Digging the registered anchor must open its reward preview' });
  assert.equal(player.bot.blockAt(anchor)?.name, 'chest', 'The observing client lost the protected chest');
  visitor.bot.closeWindow(visitor.bot.currentWindow);
}

test('protects the crate and delivers one saved reward after a full inventory is cleared', async ({ server, createPlayer, signal }) => {
  const suffix = randomUUID().slice(0, 8);
  const player = await createPlayer({ username: `Crate${suffix}` });
  const visitor = await createPlayer({ username: `Build${suffix}` });
  assert.equal(player.bot.version, '26.3');
  assert.equal(player.bot.protocolVersion, 777);
  assert.equal(player.bot.game.gameMode, 'survival');

  const serverDir = process.env.SERVER_DIR;
  assert.ok(serverDir && isAbsolute(serverDir), 'Plugwright must provide its disposable server directory');
  await poll(() => {
    server.execute('arc-crate debug');
    const log = readFileSync(join(serverDir, 'logs', 'latest.log'), 'utf8');
    return /ECIA_DEBUG .*opening_ready=true stage=ready storage_healthy=true pools=1/.test(log) || undefined;
  }, { signal, timeout: 15000, interval: 300, message: 'The synthetic crate pool never became ready' });
  const readOpening = openingReader(serverDir);

  const anchor = player.bot.entity.position.clone().set(8, 65, 8);
  const control = anchor.offset(3, 0, 0);
  await consoleCommands(server, player,
    'minecraft:fill 4 64 4 12 64 12 minecraft:stone',
    'minecraft:setblock 8 65 8 minecraft:chest',
    'minecraft:setblock 11 65 8 minecraft:chest');
  await player.teleport(8.5, 65, 6.5);
  await visitor.teleport(10.5, 65, 6.5);
  await waitUntil(() => [player, visitor].every(client =>
    [anchor, control].every(position => client.bot.blockAt(position)?.name === 'chest')),
  { signal, message: 'Both clients must receive both separate fixture chests' });
  await verifyAnchorProtection(player, visitor, anchor, control, signal);
  assert.equal(readOpening(), undefined, 'Previewing the crate must not start an opening');

  await consoleCommands(server, player, `arc-crate key ${player.username} e2e_cost 1`);
  await waitUntil(() => itemCount(player, costItem) === 1, { signal, message: 'The crate command did not issue one key' });
  const key = player.bot.inventory.items().find(item => item.name === costItem);
  assert.equal(crateKeyId(key), 'e2e_cost');
  await player.bot.equip(key, 'off-hand');
  await waitUntil(() => crateKeyId(player.bot.inventory.slots[offHandWindowSlot]) === 'e2e_cost', { signal });
  await consoleCommands(server, player, `minecraft:give ${player.username} minecraft:paper ${fullStorage}`);
  await waitUntil(() => itemCount(player, 'paper') === fullStorage, { signal, message: 'All 36 storage slots must be full' });

  const rightClick = () => player.bot.activateBlock(player.bot.blockAt(anchor), anchor.clone().set(0, 0, -1));
  const beforeMail = player.getMessageBufferIndex();
  await rightClick();
  await expect(player).toHaveReceivedMessage(/не хватает места/iu, { since: beforeMail, timeout: 15000 });
  assert.ok(!player.bot.inventory.slots[offHandWindowSlot], 'The opening must remove the one physical key from the off hand');
  assert.equal(itemCount(player, 'paper'), fullStorage, 'A refused delivery must preserve the filled inventory');
  assert.equal(itemCount(player, rewardItem), 0);
  const mail = readOpening();
  assert.equal(mail?.stage, 'MAIL');
  assert.equal(mail.selectedRewardId, 'reward_key');
  assert.ok(mail.preparedReward, 'MAIL must retain the exact prepared reward');
  const debit = JSON.parse(mail.keyWitness);
  assert.equal(debit.kind, 'KEY_DEBIT');
  assert.equal(debit.openingId, mail.id);
  assert.deepEqual(changedSlots(debit), [offHandInventorySlot]);
  assert.equal(debit.after[offHandInventorySlot], '');

  await consoleCommands(server, player, `minecraft:clear ${player.username} minecraft:paper 64`);
  await waitUntil(() => itemCount(player, 'paper') === fullStorage - 64, { signal });
  await rightClick();
  await waitUntil(() => itemCount(player, rewardItem) === 1 && readOpening()?.stage === 'DELIVERED', {
    signal, message: 'The same opening must deliver one reward after a storage slot is freed',
  });
  const delivered = readOpening();
  assert.equal(delivered.id, mail.id);
  assert.equal(delivered.preparedReward, mail.preparedReward);
  assert.equal(crateKeyId(player.bot.inventory.items().find(item => item.name === rewardItem)), 'e2e_reward');
  assert.equal(itemCount(player, 'paper'), fullStorage - 64);
  const grant = JSON.parse(delivered.deliveryWitness);
  assert.equal(grant.kind, 'REWARD_DELIVERY');
  assert.equal(grant.openingId, mail.id);
  const slots = changedSlots(grant);
  assert.equal(slots.length, 1);
  assert.equal(grant.before[slots[0]], '');
  assert.ok(grant.after[slots[0]]);

  const beforeRepeat = player.getMessageBufferIndex();
  await rightClick();
  await expect(player).toHaveReceivedMessage(/подходящий ключ/iu, { since: beforeRepeat });
  assert.equal(itemCount(player, rewardItem), 1, 'Another click must not repeat the delivery');
  assert.deepEqual(readOpening(), delivered, 'Another click must leave the single delivered opening untouched');
  assert.equal(player.bot.blockAt(anchor)?.name, 'chest');
});
