package com.y271727uy.advancedjei.feature.chess;

import com.y271727uy.advancedjei.input.AdvancedKeys;

import static com.y271727uy.advancedjei.feature.chess.ChessNetwork.*;

import com.y271727uy.advancedjei.AdvancedJEI;
import com.y271727uy.advancedjei.feature.ingredientdirectory.jei.DirectoryRecipePlugin;

import java.util.Set;
import mezz.jei.common.util.ImmutableRect2i;
import mezz.jei.gui.overlay.ingredients.IIngredientListOverlayContents;
import mezz.jei.gui.overlay.ingredients.IngredientGridWithNavigation;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.*;
import net.minecraftforge.eventbus.api.*;
import net.minecraftforge.fml.common.Mod;

import com.mojang.blaze3d.platform.InputConstants;
import org.lwjgl.glfw.GLFW;

@Mod.EventBusSubscriber(modid = AdvancedJEI.MODID, value = Dist.CLIENT)
public final class ChessOverlay {
    private static ChessPage game = new ChessPage();
    private static boolean visible;

    private static String invitation = "";

    static void receive(Packet packet) {
        switch (packet.action()) {
            case INVITE -> invitation = packet.name();
            case START_WHITE, START_BLACK -> {
                invitation = "";
                game.cancelAi();
                game = new ChessPage();
                game.opponent = packet.name();
                game.side =
                        packet.action() == Action.START_WHITE
                                ? ChessPiece.Color.WHITE
                                : ChessPiece.Color.BLACK;
            }
            case MOVE -> {
                if (game.online()) game.play(packet.move());
                return;
            }
            case END -> {
                game.cancelAi();
                game = new ChessPage();
            }
            case FAILED -> invitation = "";
            default -> {}
        }
        message(packet.action().name().toLowerCase(java.util.Locale.ROOT), packet.name());
    }

    private static void message(String key, String name) {
        Minecraft.getInstance()
                .gui
                .getChat()
                .addMessage(Component.translatable("advancedjei.chess." + key, name,
                    AdvancedKeys.CHESS.getTranslatedKeyMessage(), AdvancedKeys.ACCEPT.getTranslatedKeyMessage()));
    }

    static void invite() {
        var connection = Minecraft.getInstance().getConnection();
        if (connection == null || !CHANNEL.isRemotePresent(connection.getConnection())) {
            message("unsupported", "");
            return;
        }
        var runtime = DirectoryRecipePlugin.getJeiRuntime();
        String name = runtime == null ? "" : runtime.getIngredientFilter().getFilterText().trim();
        if (name.isEmpty() || name.length() > 16) message("hint", "");
        else CHANNEL.sendToServer(new Packet(Action.INVITE, name));
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void key(ScreenEvent.KeyPressed.Pre event) {
        if (!(event.getScreen() instanceof AbstractContainerScreen<?>) || AdvancedKeys.typing(event.getScreen())) return;
        if (shortcut(InputConstants.getKey(event.getKeyCode(), event.getScanCode()))) event.setCanceled(true);
    }

    private static boolean shortcut(InputConstants.Key key) {
        if (!active(sidebar)) {
            if (!AdvancedKeys.CHESS.pressed(key)
                || !Minecraft.getInstance().player.containerMenu.getCarried().isEmpty()) return false;
            if (layout == null) message("room", "");
            else visible = true;
        } else if (key.equals(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_ESCAPE))
                || AdvancedKeys.CHESS.pressed(key)) {
            visible = false;
            game.dragging = false;
        } else if (AdvancedKeys.RESET.pressed(key)) {
            if (game.online()) CHANNEL.sendToServer(new Packet(Action.END, ""));
            game.cancelAi();
            game = new ChessPage();
        } else if (AdvancedKeys.INVITE.pressed(key)) {
            if (!game.online()) invite();
        } else if (AdvancedKeys.ACCEPT.pressed(key)) {
            if (!game.online() && !invitation.isEmpty())
                CHANNEL.sendToServer(new Packet(Action.ACCEPT, invitation));
        } else return false;
        return true;
    }

    @SubscribeEvent
    public static void close(ScreenEvent.Closing event) {
        clearLayoutCache();
        sidebar = null;
        visible = false;
        game.dragging = false;
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        clearLayoutCache();
        sidebar = null;
        visible = false;
        invitation = "";
        game.cancelAi();
        game = new ChessPage();
    }

    private static IngredientGridWithNavigation sidebar;
    private static ChessLayout layout;
    private static ImmutableRect2i switchArea = ImmutableRect2i.EMPTY;
    private static ImmutableRect2i cachedBackground;
    private static Set<ImmutableRect2i> cachedExclusions = Set.of();
    private static ImmutableRect2i cachedBackArea;
    private static ImmutableRect2i cachedNextArea;

    private static void clearLayoutCache() {
        layout = null;
        switchArea = ImmutableRect2i.EMPTY;
        cachedBackground = null;
        cachedExclusions = Set.of();
        cachedBackArea = null;
        cachedNextArea = null;
    }

    public static void bind(IIngredientListOverlayContents contents) {
        IngredientGridWithNavigation next = contents instanceof IngredientGridWithNavigation grid ? grid : null;
        if (sidebar == next) return;
        sidebar = next;
        clearLayoutCache();
    }

    public static boolean active(Object grid) {
        return visible && grid == sidebar && layout != null;
    }

    public static boolean draw(IngredientGridWithNavigation grid, GuiGraphics graphics, int x, int y,
                               Set<ImmutableRect2i> exclusions) {
        if (grid != sidebar || !(Minecraft.getInstance().screen instanceof AbstractContainerScreen<?>)) return false;
        ImmutableRect2i background = grid.getBackgroundArea();
        if (!background.equals(cachedBackground)
            || cachedExclusions.size() != exclusions.size()
            || !cachedExclusions.equals(exclusions)) {
            cachedBackground = background;
            cachedExclusions = exclusions.isEmpty() ? Set.of() : Set.copyOf(exclusions);
            layout = ChessLayout.fit(background, exclusions);
        }
        if (layout == null) {
            visible = false;
            game.dragging = false;
            return false;
        }
        if (!visible) {
            var back = grid.getBackButtonArea();
            var next = grid.getNextPageButtonArea();
            if (!back.equals(cachedBackArea) || !next.equals(cachedNextArea)) {
                cachedBackArea = back;
                cachedNextArea = next;
                int start = back.x() + back.width();
                if (next.x() > start && back.height() > 0) {
                    switchArea = new ImmutableRect2i(start, back.y(), next.x() - start, back.height());
                } else {
                    switchArea = ImmutableRect2i.EMPTY;
                }
            }
            return false;
        }
        game.render(graphics, layout, x, y, invitation);
        return true;
    }

    public static boolean tooltip(Object grid, GuiGraphics g, int x, int y) {
        if (grid != sidebar || layout == null) return false;
        if (visible ? layout.header(x, y) : switchArea.contains(x, y)) {
            String key = visible ? (game.online() ? "leave" : "controls") : "open";
            g.renderTooltip(Minecraft.getInstance().font, Component.translatable("advancedjei.chess." + key,
                AdvancedKeys.RESET.getTranslatedKeyMessage(), AdvancedKeys.INVITE.getTranslatedKeyMessage(),
                AdvancedKeys.CHESS.getTranslatedKeyMessage()), x, y);
            return true;
        }
        return visible;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void press(ScreenEvent.MouseButtonPressed.Pre event) {
        if (layout == null || !(event.getScreen() instanceof AbstractContainerScreen<?>)) return;
        if (!AdvancedKeys.typing(event.getScreen()) && shortcut(InputConstants.Type.MOUSE.getOrCreate(event.getButton()))) {
            event.setCanceled(true);
            return;
        }
        double x = event.getMouseX(), y = event.getMouseY();
        if (!visible) {
            if (event.getButton() != 0 || !switchArea.contains(x,y)
                    || !Minecraft.getInstance().player.containerMenu.getCarried().isEmpty()) return;
            visible = true;
        } else if (layout.header(x,y)) {
            visible = false;
            game.dragging = false;
        } else if (game.contains(x,y)) {
            game.press(x, y, event.getButton());
        } else if (!sidebar.containsMouse(x,y)) return;
        event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void scroll(ScreenEvent.MouseScrolled.Pre event) {
        if (active(sidebar) && sidebar.containsMouse(event.getMouseX(),event.getMouseY())) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void release(ScreenEvent.MouseButtonReleased.Pre event) {
        if (!active(sidebar)) return;
        if (event.getButton() == 0 && game.dragging) game.release(event.getMouseX(), event.getMouseY());
        else if (!sidebar.containsMouse(event.getMouseX(), event.getMouseY())) return;
        event.setCanceled(true);
    }
}

