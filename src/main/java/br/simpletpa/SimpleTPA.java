
package br.simpletpa;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class SimpleTPA extends JavaPlugin implements Listener {

    private enum RequestType {
        TPA, HERE
    }

    private static class Request {
        UUID sender;
        RequestType type;
        BukkitTask expiration;

        Request(UUID sender, RequestType type) {
            this.sender = sender;
            this.type = type;
        }
    }

    private final Map<UUID, Request> requests = new HashMap<>();
    private final Map<UUID, UUID> outgoing = new HashMap<>();
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Map<UUID, BukkitTask> teleports = new HashMap<>();
    private final Set<UUID> disabledRequests = new HashSet<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);

        getLogger().info("SimpleTPA ativado!");
    }

    @Override
    public void onDisable() {
        for (BukkitTask task : teleports.values()) {
            task.cancel();
        }

        for (Request request : requests.values()) {
            if (request.expiration != null) {
                request.expiration.cancel();
            }
        }

        getLogger().info("SimpleTPA desativado!");
    }

    private String message(String key) {
        String prefix = getConfig().getString(
                "messages.prefix", "&8[&bSimpleTPA&8] ");

        String msg = getConfig().getString(
                "messages." + key, "&cMensagem não configurada: " + key);

        return color(prefix + msg);
    }

    private String color(String text) {
        return ChatColor.translateAlternateColorCodes('&', text);
    }

    private void send(Player player, String key) {
        player.sendMessage(message(key));
    }

    private void send(Player player, String key, String target, String value) {
        String msg = message(key).replace(target, value);
        player.sendMessage(msg);
    }

    private int setting(String key, int defaultValue) {
        return getConfig().getInt("settings." + key, defaultValue);
    }

    private boolean hasCooldown(Player player) {
        long now = System.currentTimeMillis();
        long end = cooldowns.getOrDefault(player.getUniqueId(), 0L);

        if (now >= end) {
            return false;
        }

        long remaining = (end - now + 999) / 1000;

        send(player, "cooldown", "%seconds%", String.valueOf(remaining));
        return true;
    }

    private void createRequest(Player sender, Player target, RequestType type) {

        if (sender.equals(target)) {
            send(sender, "cannot-self");
            return;
        }

        if (disabledRequests.contains(target.getUniqueId())) {
            send(sender, "requests-disabled");
            return;
        }

        if (hasCooldown(sender)) {
            return;
        }

        cancelOutgoing(sender.getUniqueId(), false);

        Request request = new Request(sender.getUniqueId(), type);

        Request previous = requests.put(target.getUniqueId(), request);

        if (previous != null) {
            if (previous.expiration != null) {
                previous.expiration.cancel();
            }

            outgoing.remove(previous.sender);
        }

        outgoing.put(sender.getUniqueId(), target.getUniqueId());

        int expiration = setting("request-expiration", 60);

        request.expiration = Bukkit.getScheduler().runTaskLater(
                this, () -> {
                    Request current = requests.get(target.getUniqueId());

                    if (current == request) {
                        requests.remove(target.getUniqueId());
                        outgoing.remove(sender.getUniqueId());

                        if (sender.isOnline()) {
                            send(sender, "expired");
                        }

                        if (target.isOnline()) {
                            send(target, "expired");
                        }
                    }
                }, expiration * 20L
        );

        cooldowns.put(
                sender.getUniqueId(),
                System.currentTimeMillis() +
                        setting("cooldown", 30) * 1000L
        );

        send(sender, "request-sent", "%player%", target.getName());

        if (type == RequestType.TPA) {
            send(target, "request-received", "%player%", sender.getName());
        } else {
            send(target, "here-request-received", "%player%", sender.getName());
        }
    }

    private void cancelOutgoing(UUID playerId, boolean notify) {
        UUID targetId = outgoing.remove(playerId);

        if (targetId == null) {
            return;
        }

        Request request = requests.get(targetId);

        if (request != null && request.sender.equals(playerId)) {
            requests.remove(targetId);

            if (request.expiration != null) {
                request.expiration.cancel();
            }

            Player target = Bukkit.getPlayer(targetId);

            if (notify && target != null) {
                send(target, "cancelled");
            }
        }
    }

    private void accept(Player target) {
        Request request = requests.remove(target.getUniqueId());

        if (request == null) {
            send(target, "no-request");
            return;
        }

        if (request.expiration != null) {
            request.expiration.cancel();
        }

        outgoing.remove(request.sender);

        Player sender = Bukkit.getPlayer(request.sender);

        if (sender == null) {
            send(target, "no-player");
            return;
        }

        send(target, "accepted");
        send(sender, "accepted");

        if (request.type == RequestType.TPA) {
            startTeleport(sender, target);
        } else {
            startTeleport(target, sender);
        }
    }

    private void deny(Player target) {
        Request request = requests.remove(target.getUniqueId());

        if (request == null) {
            send(target, "no-request");
            return;
        }

        if (request.expiration != null) {
            request.expiration.cancel();
        }

        outgoing.remove(request.sender);

        send(target, "denied");

        Player sender = Bukkit.getPlayer(request.sender);

        if (sender != null) {
            send(sender, "denied");
        }
    }

    private void startTeleport(Player player, Player destination) {

        if (teleports.containsKey(player.getUniqueId())) {
            teleports.get(player.getUniqueId()).cancel();
            teleports.remove(player.getUniqueId());
        }

        int delay = setting("teleport-delay", 5);

        Location startLocation = player.getLocation().clone();

        send(player, "teleporting", "%seconds%", String.valueOf(delay));

        BukkitTask task = new BukkitRunnable() {
            int seconds = delay;

            @Override
            public void run() {
                if (!player.isOnline() || !destination.isOnline()) {
                    cancel();
                    teleports.remove(player.getUniqueId());
                    return;
                }

                if (seconds <= 0) {
                    player.teleport(destination.getLocation());
                    send(player, "teleported");
                    teleports.remove(player.getUniqueId());
                    cancel();
                    return;
                }

                seconds--;
            }
        }.runTaskTimer(this, 0L, 20L);

        teleports.put(player.getUniqueId(), task);
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        if (!getConfig().getBoolean("settings.cancel-on-move", true)) {
            return;
        }

        Player player = event.getPlayer();

        BukkitTask task = teleports.get(player.getUniqueId());

        if (task == null) {
            return;
        }

        Location from = event.getFrom();
        Location to = event.getTo();

        if (to == null) {
            return;
        }

        if (from.getBlockX() != to.getBlockX()
                || from.getBlockY() != to.getBlockY()
                || from.getBlockZ() != to.getBlockZ()) {

            task.cancel();
            teleports.remove(player.getUniqueId());
            send(player, "moved");
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();

        cancelOutgoing(id, true);

        BukkitTask task = teleports.remove(id);

        if (task != null) {
            task.cancel();
        }

        Request incoming = requests.remove(id);

        if (incoming != null) {
            if (incoming.expiration != null) {
                incoming.expiration.cancel();
            }

            outgoing.remove(incoming.sender);

            Player sender = Bukkit.getPlayer(incoming.sender);

            if (sender != null) {
                send(sender, "expired");
            }
        }
    }

    @Override
    public boolean onCommand(
            CommandSender sender,
            Command command,
            String label,
            String[] args
    ) {

        if (!(sender instanceof Player player)) {
            sender.sendMessage("Apenas jogadores podem usar este comando.");
            return true;
        }

        String cmd = command.getName().toLowerCase();

        switch (cmd) {

            case "tpa", "tpahere" -> {
                if (args.length != 1) {
                    player.sendMessage(color("&cUse: /" + cmd + " <jogador>"));
                    return true;
                }

                Player target = Bukkit.getPlayerExact(args[0]);

                if (target == null) {
                    send(player, "no-player");
                    return true;
                }

                RequestType type = cmd.equals("tpa")
                        ? RequestType.TPA : RequestType.HERE;

                createRequest(player, target, type);
            }

            case "tpaccept" -> accept(player);

            case "tpdeny" -> deny(player);

            case "tpcancel" -> {
                if (!outgoing.containsKey(player.getUniqueId())) {
                    send(player, "no-request");
                } else {
                    cancelOutgoing(player.getUniqueId(), true);
                    send(player, "cancelled");
                }
            }

            case "tpatoggle" -> {
                UUID id = player.getUniqueId();

                if (disabledRequests.contains(id)) {
                    disabledRequests.remove(id);
                    send(player, "enabled");
                } else {
                    disabledRequests.add(id);
                    send(player, "disabled");
                }
            }

            default -> {
                return false;
            }
        }

        return true;
    }
          }
      
