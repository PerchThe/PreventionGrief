package me.ryanhamshire.GriefPrevention;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;
import org.bukkit.plugin.RegisteredServiceProvider;
import net.milkbowl.vault.permission.Permission;
import me.ryanhamshire.GriefPrevention.util.SchedulerUtil;

import java.util.UUID;

// Asynchronously loads player data without caching it in the datastore, then
// passes those data to a claim cleanup task which might decide to delete a claim for inactivity
class CleanupUnusedClaimPreTask implements Runnable {

    private static final long PLAYTIME_EXEMPT_TICKS = 48L * 60L * 60L * 20L; // 2 days in ticks
    private static final String[] EXEMPT_RANK_GROUPS = {
            "myrtle", "alerce", "sakura", "katsura", "magnolia", "jacaranda", "eucalyptus"
    };

    private final UUID ownerID;

    CleanupUnusedClaimPreTask(UUID uuid) {
        this.ownerID = uuid;
    }

    @Override
    public void run() {
        OfflinePlayer ownerInfo = Bukkit.getServer().getOfflinePlayer(ownerID);

        if (ownerInfo.isOnline() || ownerInfo.getLastPlayed() <= 0) {
            return;
        }

        // Exempt players with > 2 days of playtime
        try {
            int ticksPlayed = ownerInfo.getStatistic(Statistic.PLAY_ONE_MINUTE);
            if (ticksPlayed > PLAYTIME_EXEMPT_TICKS) {
                GriefPrevention.AddLogEntry("Skipping expiration for " + ownerInfo.getName() + " due to playtime > 2 days (" + ticksPlayed + " ticks).", CustomLogEntryTypes.Debug, true);
                return;
            }
        } catch (Throwable ignored) {
            // Fall through if statistics cannot be read for an offline player
        }

        if (Bukkit.getPluginManager().getPlugin("Vault") != null) {
            RegisteredServiceProvider<Permission> rsp = Bukkit.getServer().getServicesManager().getRegistration(Permission.class);
            if (rsp != null) {
                Permission vaultPerms = rsp.getProvider();
                if (vaultPerms.playerHas((String) null, ownerInfo, "griefprevention.dontexpire")) {
                    GriefPrevention.AddLogEntry("Skipping expiration for " + ownerInfo.getName() + " due to griefprevention.dontexpire permission.", CustomLogEntryTypes.Debug, true);
                    return;
                }
                for (String group : EXEMPT_RANK_GROUPS) {
                    boolean inGroup = false;
                    try {
                        inGroup = vaultPerms.playerInGroup((String) null, ownerInfo, group);
                    } catch (Throwable ignored) {
                    }
                    if (inGroup || vaultPerms.playerHas((String) null, ownerInfo, "group." + group)) {
                        GriefPrevention.AddLogEntry("Skipping expiration for " + ownerInfo.getName() + " due to rank " + group + " or higher.", CustomLogEntryTypes.Debug, true);
                        return;
                    }
                }
            }
        }

        PlayerData ownerData = GriefPrevention.instance.dataStore.getPlayerDataFromStorage(ownerID);
        if (ownerData == null || ownerData.getClaims().isEmpty()) {
            return;
        }

        int bonusBlocks = ownerData.getBonusClaimBlocks();
        if (bonusBlocks >= GriefPrevention.instance.config_claims_expirationExemptionBonusBlocks ||
                (bonusBlocks + ownerData.getAccruedClaimBlocks()) >= GriefPrevention.instance.config_claims_expirationExemptionTotalBlocks) {
            GriefPrevention.AddLogEntry("Player " + ownerInfo.getName() + " is exempt from claim expiration based on block counts.", CustomLogEntryTypes.Debug, true);
            return;
        }

        Claim claimToExpire = ownerData.getClaims().get(0);

        SchedulerUtil.runLaterGlobal(GriefPrevention.instance, new CleanupUnusedClaimTask(claimToExpire, ownerData, ownerInfo), 1L);
    }
}