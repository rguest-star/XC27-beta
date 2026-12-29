package id.terjun.agent;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

/** Ubin Setelan Cepat untuk memberi tugas dari mana saja. */
public class TaskTile extends TileService {
    @Override public void onStartListening() {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(AgentService.instance != null ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.updateTile();
    }

    @Override public void onClick() {
        AgentService s = AgentService.instance;
        if (isLocked()) return;
        if (s != null) s.composeFromTile();
        else Toast.makeText(this, "Aktifkan dulu izin Aksesibilitas untuk XC27.", Toast.LENGTH_LONG).show();
    }
}
