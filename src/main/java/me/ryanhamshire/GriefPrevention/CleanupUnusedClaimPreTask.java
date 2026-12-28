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

    static final long PLAYTIME_EXEMPT_TICKS = 48L * 60L * 60L * 20L; // 2 days in ticks
    static final String[] EXEMPT_RANK_GROUPS = {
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

        SchedulerUtil.runLaterGlobal(GriefPrevention.instance, new CleanupUnusedClaimTask(ownerID, ownerData, ownerInfo), 1L);
    }

    static final class ExpiryInfo {
        final long expirationDate;
        final String protectedReason;

        ExpiryInfo(long expirationDate, String protectedReason) {
            this.expirationDate = expirationDate;
            this.protectedReason = protectedReason;
        }
    }

    static ExpiryInfo computeClaimExpiry(Claim claim) {
        if (claim == null || claim.lesserBoundaryCorner == null || claim.greaterBoundaryCorner == null || claim.isAdminClaim() || claim.ownerID == null) {
            if (claim != null) claim.setExpirationDate(0L);
            return new ExpiryInfo(0L, "Admin Claim");
        }

        GriefPrevention plugin = GriefPrevention.instance;
        Claim rootClaim = claim.parent != null ? claim.parent : claim;

        // Check GPFlags NoExpiration (effective flag on claim or parent)
        if (hasNoExpirationFlag(claim) || (rootClaim != claim && hasNoExpirationFlag(rootClaim))) {
            claim.setExpirationDate(0L);
            return new ExpiryInfo(0L, "NoExpiration Flag");
        }

        OfflinePlayer ownerInfo = Bukkit.getServer().getOfflinePlayer(claim.ownerID);

        // Exempt players with > 2 days of playtime
        try {
            int ticksPlayed = ownerInfo.getStatistic(Statistic.PLAY_ONE_MINUTE);
            if (ticksPlayed > PLAYTIME_EXEMPT_TICKS) {
                claim.setExpirationDate(0L);
                return new ExpiryInfo(0L, "Playtime");
            }
        } catch (Throwable ignored) {
        }

        // Exempt by permission or rank
        if (Bukkit.getPluginManager().getPlugin("Vault") != null) {
            RegisteredServiceProvider<Permission> rsp = Bukkit.getServer().getServicesManager().getRegistration(Permission.class);
            if (rsp != null) {
                Permission vaultPerms = rsp.getProvider();
                if (vaultPerms.playerHas((String) null, ownerInfo, "griefprevention.dontexpire")) {
                    claim.setExpirationDate(0L);
                    return new ExpiryInfo(0L, "Permission");
                }
                for (String group : EXEMPT_RANK_GROUPS) {
                    boolean inGroup = false;
                    try {
                        inGroup = vaultPerms.playerInGroup((String) null, ownerInfo, group);
                    } catch (Throwable ignored) {
                    }
                    if (inGroup || vaultPerms.playerHas((String) null, ownerInfo, "group." + group)) {
                        claim.setExpirationDate(0L);
                        return new ExpiryInfo(0L, "Rank");
                    }
                }
            }
        } else if (ownerInfo.isOnline() && ownerInfo.getPlayer() != null) {
            org.bukkit.entity.Player onlineOwner = ownerInfo.getPlayer();
            if (onlineOwner.hasPermission("griefprevention.dontexpire") || onlineOwner.hasPermission("griefprevention.noexpiration")) {
                claim.setExpirationDate(0L);
                return new ExpiryInfo(0L, "Permission");
            }
            for (String group : EXEMPT_RANK_GROUPS) {
                if (onlineOwner.hasPermission("group." + group)) {
                    claim.setExpirationDate(0L);
                    return new ExpiryInfo(0L, "Rank");
                }
            }
        }

        // Exempt by bonus/total claim blocks
        PlayerData ownerData = plugin.dataStore.getPlayerData(claim.ownerID);
        if (ownerData != null) {
            int bonusBlocks = ownerData.getBonusClaimBlocks();
            if (bonusBlocks >= plugin.config_claims_expirationExemptionBonusBlocks ||
                    (bonusBlocks + ownerData.getAccruedClaimBlocks()) >= plugin.config_claims_expirationExemptionTotalBlocks) {
                claim.setExpirationDate(0L);
                return new ExpiryInfo(0L, "Claim Blocks");
            }
        }

        // Determine applicable expiration window (chest claim vs general claim)
        int topLevelCount = 0;
        if (ownerData != null) {
            for (Claim c : ownerData.getClaims()) {
                if (c != null && c.inDataStore && c.parent == null) {
                    topLevelCount++;
                }
            }
        }

        int effectiveDays = 0;
        int chestDays = plugin.config_claims_chestClaimExpirationDays;
        if (chestDays > 0 && topLevelCount == 1) {
            int radius = plugin.config_claims_automaticClaimsForNewPlayersRadius;
            int areaOfDefaultClaim = radius >= 0 ? (int) Math.pow(radius * 2 + 1, 2) : 0;
            if (rootClaim.getArea() <= areaOfDefaultClaim) {
                effectiveDays = chestDays;
            }
        }
        if (effectiveDays <= 0 && plugin.config_claims_expirationDays > 0) {
            effectiveDays = plugin.config_claims_expirationDays;
        }
        if (effectiveDays <= 0) {
            claim.setExpirationDate(0L);
            return new ExpiryInfo(0L, "Never Expires");
        }

        long lastActive = ownerInfo.isOnline() ? System.currentTimeMillis() : ownerInfo.getLastPlayed();
        if (lastActive <= 0) {
            lastActive = claim.modifiedDate != null ? claim.modifiedDate.getTime() : System.currentTimeMillis();
        }
        long computedExpiry = lastActive + (effectiveDays * 86400000L);
        claim.setExpirationDate(computedExpiry);
        return new ExpiryInfo(computedExpiry, null);
    }

    private static boolean hasNoExpirationFlag(Claim claim) {
        try {
            org.bukkit.plugin.Plugin gpFlags = Bukkit.getPluginManager().getPlugin("GPFlags");
            if (gpFlags == null || !gpFlags.isEnabled()) return false;
            Object flagManager = gpFlags.getClass().getMethod("getFlagManager").invoke(gpFlags);
            if (flagManager == null) return false;
            Object flag = flagManager.getClass()
                    .getMethod("getEffectiveFlag", org.bukkit.Location.class, String.class, Claim.class)
                    .invoke(flagManager, claim.getLesserBoundaryCorner(), "NoExpiration", claim);
            if (flag != null) {
                Object set = flag.getClass().getMethod("getSet").invoke(flag);
                if (Boolean.TRUE.equals(set)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}