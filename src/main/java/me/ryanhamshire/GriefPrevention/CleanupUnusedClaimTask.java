package me.ryanhamshire.GriefPrevention;

import me.ryanhamshire.GriefPrevention.events.ClaimExpirationEvent;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

class CleanupUnusedClaimTask implements Runnable {
    private final UUID ownerID;
    private final Claim claim;
    private final PlayerData ownerData;
    private final OfflinePlayer ownerInfo;

    CleanupUnusedClaimTask(Claim claim, PlayerData ownerData, OfflinePlayer ownerInfo) {
        this.ownerID = claim != null ? claim.ownerID : (ownerInfo != null ? ownerInfo.getUniqueId() : null);
        this.claim = claim;
        this.ownerData = ownerData;
        this.ownerInfo = ownerInfo;
    }

    CleanupUnusedClaimTask(UUID ownerID, PlayerData ownerData, OfflinePlayer ownerInfo) {
        this.ownerID = ownerID;
        this.claim = null;
        this.ownerData = ownerData;
        this.ownerInfo = ownerInfo;
    }

    @Override
    public void run() {
        GriefPrevention plugin = GriefPrevention.instance;
        if (ownerInfo == null || ownerInfo.isOnline() || ownerID == null) {
            return;
        }

        long lastPlayed = ownerInfo.getLastPlayed();
        if (lastPlayed <= 0) {
            return;
        }
        long currentTime = System.currentTimeMillis();

        // Snapshot all active top-level claims for this owner on the main thread
        List<Claim> activeClaims = new ArrayList<>();
        PlayerData liveData = plugin.dataStore.getPlayerData(ownerID);
        List<Claim> sourceClaims = liveData != null ? liveData.getClaims() : (ownerData != null ? ownerData.getClaims() : List.of());
        for (Claim c : new ArrayList<>(sourceClaims)) {
            if (c != null && c.inDataStore && !c.isAdminClaim() && c.parent == null && ownerID.equals(c.ownerID)) {
                activeClaims.add(c);
            }
        }
        if (activeClaims.isEmpty()) {
            return;
        }

        // Is this just a default new-player chest claim?
        int chestDays = plugin.config_claims_chestClaimExpirationDays;
        if (chestDays > 0 && activeClaims.size() == 1) {
            Claim singleClaim = activeClaims.get(0);
            int radius = plugin.config_claims_automaticClaimsForNewPlayersRadius;
            int areaOfDefaultClaim = radius >= 0 ? (int) Math.pow(radius * 2 + 1, 2) : 0;

            if (singleClaim.getArea() <= areaOfDefaultClaim) {
                long cutoffTime = currentTime - (chestDays * 86400000L); // Days to milliseconds

                if (lastPlayed < cutoffTime) {
                    if (expireEventCanceled(singleClaim)) return;

                    plugin.dataStore.deleteClaim(singleClaim, true, true);
                    GriefPrevention.AddLogEntry(singleClaim.getOwnerName() + "'s new player claim expired.", CustomLogEntryTypes.AdminActivity);
                    return;
                }
            }
        }

        // Check expiration on EVERY claim individually so NoExpiration flags protect only their own claim
        int expirationDays = plugin.config_claims_expirationDays;
        if (expirationDays > 0) {
            long cutoffTime = currentTime - (expirationDays * 86400000L);

            if (lastPlayed < cutoffTime) {
                int expiredCount = 0;
                int skippedCount = 0;
                String ownerName = ownerInfo.getName() != null ? ownerInfo.getName() : ownerID.toString();

                for (Claim targetClaim : activeClaims) {
                    if (!targetClaim.inDataStore) continue;
                    if (expireEventCanceled(targetClaim)) {
                        skippedCount++;
                        continue;
                    }

                    plugin.dataStore.deleteClaim(targetClaim, true, true);
                    expiredCount++;
                }

                if (expiredCount > 0) {
                    if (skippedCount == 0) {
                        GriefPrevention.AddLogEntry("All of " + ownerName + "'s claims (" + expiredCount + ") have expired.", CustomLogEntryTypes.AdminActivity);
                    } else {
                        GriefPrevention.AddLogEntry(expiredCount + " of " + ownerName + "'s claims expired (" + skippedCount + " protected/skipped).", CustomLogEntryTypes.AdminActivity);
                    }
                }
            }
        }
    }

    private boolean expireEventCanceled(Claim targetClaim) {
        ClaimExpirationEvent event = new ClaimExpirationEvent(targetClaim);
        Bukkit.getPluginManager().callEvent(event);
        return event.isCancelled();
    }
}