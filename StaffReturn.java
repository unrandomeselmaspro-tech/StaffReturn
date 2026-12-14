package com.troll.staffreturn;

import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * StaffReturn - Addon de MaxStaff.
 * Al entrar al modo staff guarda tu posicion y, al salir, te devuelve ahi.
 */
public class StaffReturn extends JavaPlugin implements Listener {

    private Object staffManager;
    private Method isInStaffMode;
    private boolean errorAvisado = false;

    /** Ultimo estado conocido de cada jugador (true = en modo staff). */
    private final Map<UUID, Boolean> estado = new HashMap<>();
    /** Ultima posicion del jugador mientras NO estaba en modo staff. */
    private final Map<UUID, Location> fuera = new HashMap<>();
    /** Posiciones guardadas de quienes estan en modo staff (se guardan en disco). */
    private final Map<UUID, Location> guardadas = new HashMap<>();

    private File dataFile;

    @Override
    public void onEnable() {
        getConfig().addDefault("message", "&aHas vuelto a tu posicion anterior.");
        getConfig().addDefault("return-delay-ticks", 2);
        getConfig().addDefault("check-interval-ticks", 1);
        getConfig().options().copyDefaults(true);
        saveConfig();

        Plugin ms = Bukkit.getPluginManager().getPlugin("MaxStaff");
        if (ms == null || !ms.isEnabled()) {
            getLogger().severe("No se encontro MaxStaff. Desactivando StaffReturn.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        try {
            Method getSm = ms.getClass().getMethod("getStaffManager");
            staffManager = getSm.invoke(ms);
            try {
                isInStaffMode = staffManager.getClass().getMethod("isInStaffMode", Player.class);
            } catch (NoSuchMethodException e) {
                isInStaffMode = staffManager.getClass().getDeclaredMethod("isInStaffMode", Player.class);
                isInStaffMode.setAccessible(true);
            }
        } catch (Exception e) {
            getLogger().severe("No pude conectarme al StaffManager de MaxStaff: " + e);
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        dataFile = new File(getDataFolder(), "data.yml");
        cargarDatos();

        Bukkit.getPluginManager().registerEvents(this, this);

        long intervalo = Math.max(1L, getConfig().getLong("check-interval-ticks", 1L));
        Bukkit.getScheduler().runTaskTimer(this, this::tick, 20L, intervalo);

        getLogger().info("StaffReturn activado: volveras a tu posicion al salir del modo staff.");
    }

    @Override
    public void onDisable() {
        guardarDatos();
    }

    // ------------------------------------------------------------------
    // Deteccion de entrada/salida del modo staff
    // ------------------------------------------------------------------
    private void tick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID id = p.getUniqueId();
            boolean ahora = enStaff(p);
            Boolean antes = estado.put(id, ahora);

            if (antes == null) {
                // Primera vez que lo vemos (acaba de entrar al servidor).
                if (!ahora) {
                    Location pendiente = guardadas.remove(id);
                    if (pendiente != null) {
                        guardarDatos();
                        volver(p, pendiente);
                    }
                }
            } else if (!antes && ahora) {
                // Entro al modo staff: guardamos donde estaba justo antes.
                Location base = fuera.get(id);
                if (base == null) base = p.getLocation();
                guardadas.put(id, base.clone());
                guardarDatos();
            } else if (antes && !ahora) {
                // Salio del modo staff: lo devolvemos.
                Location destino = guardadas.remove(id);
                guardarDatos();
                if (destino != null) volver(p, destino);
            }

            if (!ahora) {
                fuera.put(id, p.getLocation());
            }
        }
    }

    private boolean enStaff(Player p) {
        try {
            return (boolean) isInStaffMode.invoke(staffManager, p);
        } catch (Exception e) {
            if (!errorAvisado) {
                errorAvisado = true;
                getLogger().warning("Error consultando el modo staff de MaxStaff: " + e);
            }
            return false;
        }
    }

    private void volver(Player p, Location destino) {
        if (destino.getWorld() == null) return;
        long delay = Math.max(0L, getConfig().getLong("return-delay-ticks", 2L));
        String msg = getConfig().getString("message", "");
        Location d = destino.clone();

        // Pequena espera para que MaxStaff termine de restaurar al jugador antes de moverlo.
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!p.isOnline()) return;
            p.teleportAsync(d).thenAccept(ok -> {
                if (Boolean.TRUE.equals(ok) && msg != null && !msg.isEmpty()) {
                    p.sendMessage(LegacyComponentSerializer.legacyAmpersand().deserialize(msg));
                }
            });
        }, delay);
    }

    // ------------------------------------------------------------------
    // Si sale del servidor estando en modo staff, la posicion queda guardada
    // en data.yml y se aplica cuando vuelva a entrar y ya no este en staff.
    // ------------------------------------------------------------------
    @EventHandler(priority = EventPriority.MONITOR)
    public void alSalir(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        estado.remove(id);
        fuera.remove(id);
    }

    // ------------------------------------------------------------------
    // Guardado en disco
    // ------------------------------------------------------------------
    private void cargarDatos() {
        guardadas.clear();
        if (!dataFile.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(dataFile);
        ConfigurationSection sec = y.getConfigurationSection("locations");
        if (sec == null) return;
        for (String k : sec.getKeys(false)) {
            try {
                Location l = y.getLocation("locations." + k);
                if (l != null) guardadas.put(UUID.fromString(k), l);
            } catch (Exception ex) {
                getLogger().warning("No pude cargar una posicion guardada (" + k + "): " + ex.getMessage());
            }
        }
    }

    private void guardarDatos() {
        if (dataFile == null) return;
        try {
            getDataFolder().mkdirs();
            YamlConfiguration y = new YamlConfiguration();
            guardadas.forEach((id, l) -> y.set("locations." + id, l));
            y.save(dataFile);
        } catch (IOException e) {
            getLogger().warning("No pude guardar data.yml: " + e.getMessage());
        }
    }
}
