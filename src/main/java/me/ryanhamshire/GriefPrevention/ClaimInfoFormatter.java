package me.ryanhamshire.GriefPrevention;

import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;

final class ClaimInfoFormatter {

    private static final TextColor PRIMARY = TextColor.color(0x48AB76);
    private static final TextColor ACCENT = TextColor.color(0x7DB597);
    private static final TextColor MUTED = NamedTextColor.GRAY;
    private static final TextColor DARK = NamedTextColor.DARK_GRAY;
    private static final TextColor WHITE = NamedTextColor.WHITE;

    private static final int MAX_HOVER_NAMES = 24;

    private ClaimInfoFormatter() {
    }

    static void sendClaimInfo(GriefPrevention gp, Player player, Claim claim) {
        Location loc = player.getLocation();
        Location lesser = claim.getLesserBoundaryCorner();
        Location greater = claim.getGreaterBoundaryCorner();

        String ownerName = claim.isAdminClaim() ? "Administrator" : claim.getOwnerName();
        boolean isSubclaim = claim.parent != null;
        Long claimId = claim.getID();

        int width = claim.getWidth();
        int length = claim.getHeight();
        int area = claim.getArea();
        int midX = (lesser.getBlockX() + greater.getBlockX()) / 2;
        int midZ = (lesser.getBlockZ() + greater.getBlockZ()) / 2;

        String worldName = lesser.getWorld() != null ? lesser.getWorld().getName() : "Unknown";
        String biomeKey = null;
        String biomeDisplay;
        String biomeFooter;
        if (claim.contains(loc, true, false)) {
            biomeKey = loc.getBlock().getBiome().getKey().toString();
            biomeDisplay = formatBiomeKey(loc.getBlock().getBiome().getKey().getKey());
            biomeFooter = "Biome at your current block";
        } else if (lesser.getWorld() != null && lesser.getWorld().isChunkLoaded(midX >> 4, midZ >> 4)) {
            int sampleY = Math.max(lesser.getWorld().getMinHeight(), Math.min(lesser.getWorld().getMaxHeight() - 1, 64));
            org.bukkit.block.Biome b = lesser.getWorld().getBiome(midX, sampleY, midZ);
            biomeKey = b.getKey().toString();
            biomeDisplay = formatBiomeKey(b.getKey().getKey());
            biomeFooter = "Biome at claim center";
        } else {
            biomeDisplay = "Unloaded";
            biomeFooter = "Chunk is currently unloaded";
        }

        // Collect direct + inherited trust entries (matching /trustlist semantics)
        ArrayList<String> directBuilders = new ArrayList<>();
        ArrayList<String> directContainers = new ArrayList<>();
        ArrayList<String> directAccessors = new ArrayList<>();
        ArrayList<String> directManagers = new ArrayList<>();
        claim.getPermissions(directBuilders, directContainers, directAccessors, directManagers);

        ArrayList<String> inheritedBuilders = new ArrayList<>();
        ArrayList<String> inheritedContainers = new ArrayList<>();
        ArrayList<String> inheritedAccessors = new ArrayList<>();
        ArrayList<String> inheritedManagers = new ArrayList<>();

        boolean canInherit = claim.parent != null
                && claim.parent.parent == null
                && !claim.getSubclaimRestrictions()
                && !claim.is3D();
        if (canInherit) {
            claim.parent.getPermissions(inheritedBuilders, inheritedContainers, inheritedAccessors, inheritedManagers);
            inheritedBuilders.removeIf(id -> claim.isPermissionDenied(id, ClaimPermission.Build));
            inheritedContainers.removeIf(id -> claim.isPermissionDenied(id, ClaimPermission.Inventory));
            inheritedAccessors.removeIf(id -> claim.isPermissionDenied(id, ClaimPermission.Access));
            inheritedManagers.removeIf(id -> claim.isPermissionDenied(id, ClaimPermission.Manage));
        }

        List<String> buildNames = resolveTrustNames(gp, directBuilders, inheritedBuilders);
        List<String> containerNames = resolveTrustNames(gp, directContainers, inheritedContainers);
        List<String> accessNames = resolveTrustNames(gp, directAccessors, inheritedAccessors);
        List<String> managerNames = resolveTrustNames(gp, directManagers, inheritedManagers);

        // Collect GPFlags (name -> optional parameters)
        Map<String, String> activeFlags = new LinkedHashMap<>();
        boolean hasNoExpiryFlag = false;
        try {
            Class<?> gpFlagsClass = Class.forName("me.ryanhamshire.GPFlags.GPFlags");
            Object gpFlags = gpFlagsClass.getMethod("getInstance").invoke(null);
            if (gpFlags != null) {
                Object flagManager = gpFlagsClass.getMethod("getFlagManager").invoke(gpFlags);
                Object flagsObj = flagManager.getClass().getMethod("getFlags", Claim.class).invoke(flagManager, claim);
                if (flagsObj instanceof Collection<?> col) {
                    for (Object f : col) {
                        Boolean set = (Boolean) f.getClass().getMethod("getSet").invoke(f);
                        if (Boolean.TRUE.equals(set)) {
                            Object def = f.getClass().getMethod("getFlagDefinition").invoke(f);
                            String fname = (String) def.getClass().getMethod("getName").invoke(def);
                            String params = null;
                            try {
                                Object pObj = f.getClass().getMethod("getParameters").invoke(f);
                                if (pObj != null && !pObj.toString().isBlank()) {
                                    params = pObj.toString().trim();
                                }
                            } catch (Throwable ignored) {}
                            if (fname != null) {
                                activeFlags.put(fname, params);
                                if (fname.equalsIgnoreCase("NoExpiration")) {
                                    hasNoExpiryFlag = true;
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}

        // Expiry calculation
        CleanupUnusedClaimPreTask.ExpiryInfo expiryInfo = CleanupUnusedClaimPreTask.computeClaimExpiry(claim);

        // Divider
        Component divider = Component.text("                                             ", DARK, TextDecoration.STRIKETHROUGH);

        // 1. Header line
        TextComponent.Builder headerHover = Component.text()
                .append(Component.text(isSubclaim ? "Subclaim" : "Claim", PRIMARY, TextDecoration.BOLD));
        if (claimId != null) {
            headerHover.append(Component.text(" #" + claimId, MUTED));
        }
        if (isSubclaim && claim.parent.getID() != null) {
            headerHover.append(Component.newline())
                    .append(Component.text("Parent Claim: ", MUTED))
                    .append(Component.text("#" + claim.parent.getID(), WHITE));
        } else if (!isSubclaim && claim.children != null && !claim.children.isEmpty()) {
            headerHover.append(Component.newline())
                    .append(Component.text("Subclaims: ", MUTED))
                    .append(Component.text(String.valueOf(claim.children.size()), WHITE));
        }
        headerHover.append(Component.newline())
                .append(Component.text("World: ", MUTED))
                .append(Component.text(worldName, WHITE))
                .append(Component.newline())
                .append(Component.text("Corners: ", MUTED))
                .append(Component.text("(" + lesser.getBlockX() + ", " + lesser.getBlockZ() + ") → (" + greater.getBlockX() + ", " + greater.getBlockZ() + ")", ACCENT));
        if (claim.is3D()) {
            headerHover.append(Component.newline())
                    .append(Component.text("Y Range: ", MUTED))
                    .append(Component.text(lesser.getBlockY() + " to " + greater.getBlockY(), ACCENT));
        }
        if (claimId != null) {
            headerHover.append(Component.newline())
                    .append(Component.text("Click to copy claim ID", DARK, TextDecoration.ITALIC));
        }

        TextComponent.Builder headerLine = Component.text()
                .append(Component.text("Claim Info", PRIMARY, TextDecoration.BOLD));
        if (claimId != null) {
            headerLine.append(Component.text(" (#" + claimId + ")", DARK));
        }
        if (isSubclaim) {
            headerLine.append(Component.text(" (Subclaim)", MUTED));
        }
        Component headerComp = headerLine.build().hoverEvent(HoverEvent.showText(headerHover.build()));
        if (claimId != null) {
            headerComp = headerComp.clickEvent(ClickEvent.copyToClipboard(String.valueOf(claimId)));
        }

        // 2. Owner line
        Component ownerComp;
        if (claim.isAdminClaim()) {
            Component ownerHover = Component.text()
                    .append(Component.text("Administrator Claim", PRIMARY, TextDecoration.BOLD))
                    .append(Component.newline())
                    .append(Component.text("Managed by server staff", MUTED))
                    .build();
            ownerComp = Component.text(ownerName, ACCENT).hoverEvent(HoverEvent.showText(ownerHover));
        } else {
            UUID ownerUuid = claim.getOwnerID();
            Player onlineOwner = ownerUuid != null ? Bukkit.getPlayer(ownerUuid) : null;
            boolean visibleOnline = onlineOwner != null && onlineOwner.isOnline() && player.canSee(onlineOwner);
            Component ownerHover = Component.text()
                    .append(Component.text(ownerName, PRIMARY, TextDecoration.BOLD))
                    .append(Component.newline())
                    .append(Component.text("Status: ", MUTED))
                    .append(visibleOnline ? Component.text("Online", PRIMARY) : Component.text("Offline", MUTED))
                    .append(Component.newline())
                    .append(Component.text("Click to view /playerinfo " + ownerName, DARK, TextDecoration.ITALIC))
                    .build();
            ownerComp = Component.text(ownerName, ACCENT)
                    .hoverEvent(HoverEvent.showText(ownerHover))
                    .clickEvent(ClickEvent.runCommand("/playerinfo " + ownerName));
        }
        Component ownerLine = bullet("Owner: ").append(ownerComp);

        // 3. Size line
        TextComponent.Builder sizeHover = Component.text()
                .append(Component.text("Claim Bounds", PRIMARY, TextDecoration.BOLD))
                .append(Component.newline())
                .append(Component.text("X: ", MUTED)).append(Component.text(lesser.getBlockX() + " to " + greater.getBlockX(), WHITE))
                .append(Component.newline())
                .append(Component.text("Z: ", MUTED)).append(Component.text(lesser.getBlockZ() + " to " + greater.getBlockZ(), WHITE));
        if (claim.is3D()) {
            sizeHover.append(Component.newline())
                    .append(Component.text("Y: ", MUTED)).append(Component.text(lesser.getBlockY() + " to " + greater.getBlockY(), WHITE));
        }
        sizeHover.append(Component.newline())
                .append(Component.text("Center: ", MUTED)).append(Component.text(midX + ", " + midZ, ACCENT))
                .append(Component.newline())
                .append(Component.text("Click to copy center coordinates", DARK, TextDecoration.ITALIC));

        Component sizeValue = Component.text()
                .append(Component.text(width + " × " + length + " ", ACCENT))
                .append(Component.text("(" + String.format("%,d", area) + " blocks)", MUTED))
                .build()
                .hoverEvent(HoverEvent.showText(sizeHover.build()))
                .clickEvent(ClickEvent.copyToClipboard(midX + " " + midZ));
        Component sizeLine = bullet("Size: ").append(sizeValue);

        // 4. Biome line
        TextComponent.Builder biomeHoverBuilder = Component.text()
                .append(Component.text(biomeDisplay, PRIMARY, TextDecoration.BOLD));
        if (biomeKey != null) {
            biomeHoverBuilder.append(Component.newline())
                    .append(Component.text("Key: ", MUTED)).append(Component.text(biomeKey, WHITE));
        }
        biomeHoverBuilder.append(Component.newline())
                .append(Component.text(biomeFooter, DARK, TextDecoration.ITALIC));
        Component biomeLine = bullet("Biome: ")
                .append(Component.text(biomeDisplay, ACCENT).hoverEvent(HoverEvent.showText(biomeHoverBuilder.build())));

        // 5. Trusted line — each category individually hoverable + clickable (/trustlist)
        Component buildPart = buildTrustSegment(
                buildNames.size() + " Build",
                "Build Trust",
                "Can build, break, open containers & interact",
                buildNames
        );
        Component containerPart = buildTrustSegment(
                containerNames.size() + " Container",
                "Container Trust",
                "Can open chests, containers, crops & animals",
                containerNames
        );
        Component accessPart = buildTrustSegment(
                accessNames.size() + " Access",
                "Access Trust",
                "Can use buttons, levers, doors & beds",
                accessNames
        );
        Component managerPart = buildTrustSegment(
                managerNames.size() + " Manager",
                "Managers",
                "Can manage trust & subclaims",
                managerNames
        );

        Component trustedLine = bullet("Trusted: ")
                .append(buildPart)
                .append(Component.text(" | ", DARK))
                .append(containerPart)
                .append(Component.text(" | ", DARK))
                .append(accessPart)
                .append(Component.text(" | ", DARK))
                .append(managerPart);

        // 6. Settings line — each flag individually hoverable + clickable (/claim settings)
        TextComponent.Builder settingsLine = Component.text().append(bullet("Settings: "));
        if (activeFlags.isEmpty()) {
            Component noneHover = Component.text()
                    .append(Component.text("No claim settings active", MUTED))
                    .append(Component.newline())
                    .append(Component.text("Click to open /claim settings", DARK, TextDecoration.ITALIC))
                    .build();
            settingsLine.append(Component.text("None", MUTED)
                    .hoverEvent(HoverEvent.showText(noneHover))
                    .clickEvent(ClickEvent.runCommand("/claim settings")));
        } else {
            int idx = 0;
            for (Map.Entry<String, String> entry : activeFlags.entrySet()) {
                if (idx++ > 0) {
                    settingsLine.append(Component.text(", ", DARK));
                }
                String flagName = entry.getKey();
                String params = entry.getValue();
                TextComponent.Builder flagHover = Component.text()
                        .append(Component.text(flagName, PRIMARY, TextDecoration.BOLD));
                if (params != null && !params.isEmpty()) {
                    flagHover.append(Component.newline())
                            .append(Component.text("Value: ", MUTED))
                            .append(Component.text(params, WHITE));
                } else {
                    flagHover.append(Component.newline())
                            .append(Component.text("Enabled on this claim", MUTED));
                }
                flagHover.append(Component.newline())
                        .append(Component.text("Click to open /claim settings", DARK, TextDecoration.ITALIC));
                settingsLine.append(Component.text(flagName, ACCENT)
                        .hoverEvent(HoverEvent.showText(flagHover.build()))
                        .clickEvent(ClickEvent.runCommand("/claim settings")));
            }
        }

        // 7. Expiry line
        Component expiryValue;
        if (expiryInfo.expirationDate == 0L) {
            String reason = expiryInfo.protectedReason;
            boolean showReason = reason != null && !reason.isEmpty()
                    && !claim.isAdminClaim()
                    && !hasNoExpiryFlag
                    && !"NoExpiration Flag".equals(reason)
                    && !"Admin Claim".equals(reason);
            String hoverReason = claim.isAdminClaim() ? "Admin Claim"
                    : (hasNoExpiryFlag ? "NoExpiration Flag"
                    : (reason != null && !reason.isEmpty() ? reason : "Protected"));
            Component expiryHover = Component.text()
                    .append(Component.text("Claim Protected", PRIMARY, TextDecoration.BOLD))
                    .append(Component.newline())
                    .append(Component.text("Reason: ", MUTED)).append(Component.text(hoverReason, WHITE))
                    .append(Component.newline())
                    .append(Component.text("This claim will not automatically expire.", DARK, TextDecoration.ITALIC))
                    .build();
            TextComponent.Builder expBuilder = Component.text().append(Component.text("Protected", PRIMARY));
            if (showReason) {
                expBuilder.append(Component.text(" (" + reason + ")", MUTED));
            }
            expiryValue = expBuilder.build().hoverEvent(HoverEvent.showText(expiryHover));
        } else {
            long remaining = expiryInfo.expirationDate - System.currentTimeMillis();
            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm 'UTC'");
            sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
            String dateStr = sdf.format(new Date(expiryInfo.expirationDate));
            if (remaining <= 0) {
                Component expiryHover = Component.text()
                        .append(Component.text("Claim Expired", NamedTextColor.RED, TextDecoration.BOLD))
                        .append(Component.newline())
                        .append(Component.text("Expired on: ", MUTED)).append(Component.text(dateStr, WHITE))
                        .append(Component.newline())
                        .append(Component.text("Queued for removal on the next cleanup sweep.", DARK, TextDecoration.ITALIC))
                        .build();
                expiryValue = Component.text()
                        .append(Component.text("Expired ", NamedTextColor.RED))
                        .append(Component.text("(Pending cleanup)", MUTED))
                        .build()
                        .hoverEvent(HoverEvent.showText(expiryHover));
            } else {
                String friendly = gp.getFriendlyTimeString(remaining);
                Component expiryHover = Component.text()
                        .append(Component.text("Scheduled Expiry", NamedTextColor.YELLOW, TextDecoration.BOLD))
                        .append(Component.newline())
                        .append(Component.text("Expires on: ", MUTED)).append(Component.text(dateStr, WHITE))
                        .append(Component.newline())
                        .append(Component.text("Resets whenever the owner logs in.", DARK, TextDecoration.ITALIC))
                        .build();
                expiryValue = Component.text()
                        .append(Component.text("Expires in ", NamedTextColor.YELLOW))
                        .append(Component.text(friendly, WHITE))
                        .build()
                        .hoverEvent(HoverEvent.showText(expiryHover));
            }
        }
        Component expiryLine = bullet("Expiry: ").append(expiryValue);

        // Send all lines via Adventure Audience
        Audience audience = (Audience) player;
        audience.sendMessage(divider);
        audience.sendMessage(headerComp);
        audience.sendMessage(ownerLine);
        audience.sendMessage(sizeLine);
        audience.sendMessage(biomeLine);
        audience.sendMessage(trustedLine);
        audience.sendMessage(settingsLine.build());
        audience.sendMessage(expiryLine);
        audience.sendMessage(divider);
    }

    private static Component bullet(String label) {
        return Component.text()
                .append(Component.text(" • ", DARK))
                .append(Component.text(label, WHITE))
                .build();
    }

    private static List<String> resolveTrustNames(GriefPrevention gp, List<String> direct, List<String> inherited) {
        Set<String> seen = new LinkedHashSet<>();
        List<String> names = new ArrayList<>();
        for (String entry : direct) {
            if (seen.add(entry)) {
                names.add(formatTrustEntry(gp, entry, false));
            }
        }
        for (String entry : inherited) {
            if (seen.add(entry)) {
                names.add(formatTrustEntry(gp, entry, true));
            }
        }
        return names;
    }

    private static String formatTrustEntry(GriefPrevention gp, String entry, boolean inherited) {
        String name;
        if ("public".equalsIgnoreCase(entry)) {
            name = "Everyone (public)";
        } else {
            name = gp.trustEntryToPlayerName(entry);
        }
        return inherited ? name + " (inherited)" : name;
    }

    private static Component buildTrustSegment(String label, String title, String description, List<String> names) {
        TextComponent.Builder hover = Component.text()
                .append(Component.text(title + " (" + names.size() + ")", PRIMARY, TextDecoration.BOLD))
                .append(Component.newline())
                .append(Component.text(description, MUTED));

        hover.append(Component.newline());
        if (names.isEmpty()) {
            hover.append(Component.newline())
                    .append(Component.text("None", MUTED, TextDecoration.ITALIC));
        } else {
            int shown = Math.min(names.size(), MAX_HOVER_NAMES);
            for (int i = 0; i < shown; i++) {
                hover.append(Component.newline())
                        .append(Component.text("• ", DARK))
                        .append(Component.text(names.get(i), WHITE));
            }
            if (names.size() > MAX_HOVER_NAMES) {
                hover.append(Component.newline())
                        .append(Component.text("+" + (names.size() - MAX_HOVER_NAMES) + " more...", MUTED, TextDecoration.ITALIC));
            }
        }

        hover.append(Component.newline())
                .append(Component.newline())
                .append(Component.text("Click to run /trustlist", DARK, TextDecoration.ITALIC));

        return Component.text(label, ACCENT)
                .hoverEvent(HoverEvent.showText(hover.build()))
                .clickEvent(ClickEvent.runCommand("/trustlist"));
    }

    private static String formatBiomeKey(String rawKey) {
        String biomeRaw = rawKey.replace('_', ' ');
        StringBuilder biomeFmt = new StringBuilder();
        for (String w : biomeRaw.split(" ")) {
            if (!w.isEmpty()) {
                biomeFmt.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1)).append(' ');
            }
        }
        return biomeFmt.toString().trim();
    }

    static void sendClaimListRow(GriefPrevention gp, Player player, Claim claim) {
        Location lesser = claim.getLesserBoundaryCorner();
        Location greater = claim.getGreaterBoundaryCorner();
        Long claimId = claim.getID();
        int width = claim.getWidth();
        int length = claim.getHeight();
        int area = claim.getArea();
        int midX = (lesser.getBlockX() + greater.getBlockX()) / 2;
        int midZ = (lesser.getBlockZ() + greater.getBlockZ()) / 2;
        String worldName = lesser.getWorld() != null ? lesser.getWorld().getName() : "Unknown";

        TextComponent.Builder hover = Component.text()
                .append(Component.text("Claim" + (claimId != null ? " #" + claimId : ""), PRIMARY, TextDecoration.BOLD))
                .append(Component.newline())
                .append(Component.text("World: ", MUTED)).append(Component.text(worldName, WHITE))
                .append(Component.newline())
                .append(Component.text("Size: ", MUTED))
                .append(Component.text(width + " × " + length + " (" + String.format("%,d", area) + " blocks)", ACCENT))
                .append(Component.newline())
                .append(Component.text("Bounds: ", MUTED))
                .append(Component.text("(" + lesser.getBlockX() + ", " + lesser.getBlockZ() + ") → (" + greater.getBlockX() + ", " + greater.getBlockZ() + ")", WHITE))
                .append(Component.newline())
                .append(Component.text("Center: ", MUTED))
                .append(Component.text(midX + ", " + midZ, ACCENT));
        if (claim.children != null && !claim.children.isEmpty()) {
            hover.append(Component.newline())
                    .append(Component.text("Subclaims: ", MUTED))
                    .append(Component.text(String.valueOf(claim.children.size()), WHITE));
        }
        if (claimId != null) {
            hover.append(Component.newline())
                    .append(Component.text("Click to view /claiminfo #" + claimId, DARK, TextDecoration.ITALIC));
        }

        String rowText = GriefPrevention.getfriendlyLocationString(lesser)
                + gp.dataStore.getMessage(Messages.ContinueBlockMath, String.valueOf(area));

        TextComponent.Builder row = Component.text()
                .append(Component.text(" • ", DARK))
                .append(Component.text(rowText, NamedTextColor.YELLOW));
        if (claimId != null) {
            row.append(Component.text(" (#" + claimId + ")", DARK));
        }

        Component comp = row.build().hoverEvent(HoverEvent.showText(hover.build()));
        if (claimId != null) {
            comp = comp.clickEvent(ClickEvent.runCommand("/claiminfo " + claimId));
        }
        String coordsStr = midX + " " + midZ;
        Component copyBtn = Component.text(" [Copy]", ACCENT)
                .hoverEvent(HoverEvent.showText(Component.text("Click to copy center coordinates (" + midX + ", " + midZ + ")", ACCENT)))
                .clickEvent(ClickEvent.copyToClipboard(coordsStr));
        ((Audience) player).sendMessage(comp.append(copyBtn));
    }

    static void sendClaimListPagination(Player player, String baseCmd, int page, int maxPages) {
        TextComponent.Builder nav = Component.text();
        if (page > 1) {
            nav.append(Component.text("[◀ Prev]", PRIMARY, TextDecoration.BOLD)
                    .hoverEvent(HoverEvent.showText(Component.text("Go to page " + (page - 1), MUTED)))
                    .clickEvent(ClickEvent.runCommand(baseCmd + " " + (page - 1))));
        } else {
            nav.append(Component.text("[◀ Prev]", DARK));
        }
        nav.append(Component.text("  Page " + page + " of " + maxPages + "  ", MUTED));
        if (page < maxPages) {
            nav.append(Component.text("[Next ▶]", PRIMARY, TextDecoration.BOLD)
                    .hoverEvent(HoverEvent.showText(Component.text("Go to page " + (page + 1), MUTED)))
                    .clickEvent(ClickEvent.runCommand(baseCmd + " " + (page + 1))));
        } else {
            nav.append(Component.text("[Next ▶]", DARK));
        }
        ((Audience) player).sendMessage(nav.build());
    }

    static void sendAbandonConfirmPrompt(Player player, Claim claim, boolean deleteTopLevelClaim) {
        Long claimId = claim.getID();
        int area = claim.getArea();
        int subclaims = claim.children != null ? claim.children.size() : 0;
        String confirmCmd = deleteTopLevelClaim ? "/abandontoplevelclaim confirm" : "/abandonclaim confirm";
        String baseCmd = deleteTopLevelClaim ? "/abandontoplevelclaim" : "/abandonclaim";

        StringBuilder details = new StringBuilder();
        if (claimId != null) {
            details.append("#").append(claimId).append(", ");
        }
        details.append(String.format("%,d", area)).append(" blocks");
        if (subclaims > 0) {
            details.append(", ").append(subclaims).append(subclaims == 1 ? " subclaim" : " subclaims");
        }

        Component warning = Component.text()
                .append(Component.text("⚠ ", NamedTextColor.RED, TextDecoration.BOLD))
                .append(Component.text("You are about to permanently abandon a large claim ", NamedTextColor.YELLOW))
                .append(Component.text("(" + details + ")", WHITE))
                .append(Component.text(".", NamedTextColor.YELLOW))
                .build();

        Component confirmBtn = Component.text("[✔ Click to Confirm]", NamedTextColor.RED, TextDecoration.BOLD)
                .hoverEvent(HoverEvent.showText(Component.text("Click to permanently delete this claim", NamedTextColor.RED)))
                .clickEvent(ClickEvent.runCommand(confirmCmd));

        Component actionLine = Component.text()
                .append(Component.text("  ", DARK))
                .append(confirmBtn)
                .append(Component.text(" or run ", MUTED))
                .append(Component.text(baseCmd, WHITE))
                .append(Component.text(" again within 20s.", MUTED))
                .build();

        Audience audience = (Audience) player;
        audience.sendMessage(warning);
        audience.sendMessage(actionLine);
    }
}
