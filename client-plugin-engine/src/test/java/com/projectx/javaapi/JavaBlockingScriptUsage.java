package com.projectx.javaapi;

import com.projectx.script.BlockingScript;
import com.projectx.script.ScriptCategory;
import com.projectx.script.ScriptDescription;
import com.projectx.script.Wait;

import static com.projectx.script.api.APIKt.getInventory;

@ScriptDescription(name = "Java blocking usage", version = "1.0.0", author = "test", description = "", category = ScriptCategory.OTHER)
public class JavaBlockingScriptUsage extends BlockingScript {
    @Override
    public void onLoop() {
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
