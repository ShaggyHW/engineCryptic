package com.projectx.javaapi;

import com.projectx.game.nxt.entity.Projectile;
import com.projectx.game.nxt.entity.player.Player;
import com.projectx.script.BlockingScript;
import com.projectx.script.ScriptCategory;
import com.projectx.script.ScriptDescription;
import com.projectx.script.Wait;
import com.projectx.script.api.BarIcon;
import com.projectx.script.api.BuffBarsKt;
import world.gregs.voidps.type.Tile;

import static com.projectx.script.api.AbilitiesKt.castAbility;
import static com.projectx.script.api.APIKt.getInventory;
import static com.projectx.script.api.APIKt.getLocalPlayer;
import static com.projectx.script.api.APIKt.getProjectiles;
import static com.projectx.script.api.APIKt.tileFlags;

@ScriptDescription(name = "Java blocking usage", version = "1.0.0", author = "test", description = "", category = ScriptCategory.OTHER)
public class JavaBlockingScriptUsage extends BlockingScript {
    private static final int DEATH_SKULLS = 7882;
    private static final int VENGEANCE = 14423;

    @Override
    public void onStart() {
        setLoopOnServerTick();
    }

    @Override
    public void onTickLoop() {
        if (!BuffBarsKt.hasBuffIcon(VENGEANCE) && !BuffBarsKt.hasDebuffIcon(VENGEANCE)) castAbility("Vengeance");
    }

    @Override
    public void onLoop() {
        Player me = getLocalPlayer();
        for (Projectile skull : getProjectiles()) {
            if (skull.getId() != DEATH_SKULLS) continue;
            Tile landing = skull.getDestination();
            Tile from = skull.getOrigin();
            boolean onMe = skull.landsOn(me.getTileX(), me.getTileY());
            if (onMe && landing != null && from != null && skull.getDestinationFineX() + skull.getOriginFineY() > 0) return;
        }
        boolean lowered = (tileFlags(me.getTileX(), me.getTileY(), me.getPlane()) & 0x2) != 0;
        BarIcon cooldown = BuffBarsKt.debuffBarIcon(VENGEANCE);
        String left = cooldown == null ? "" : cooldown.getText() + cooldown.getGraphicId() + cooldown.getIcon().getComponentId();
        int icons = BuffBarsKt.buffBarIcons().size() + BuffBarsKt.debuffBarIcons().size();
        if (lowered && left.isEmpty() && icons < 0) return;

        if (getInventory().isFull()) {
            boolean opened = await(Wait.openNearestBank());
            if (!opened) sleep(600);
            return;
        }
        boolean spaceFreed = sleepUntil(3000, () -> !getInventory().isFull());
        sleep(250, 50);
        if (!spaceFreed) stop();
    }
}
