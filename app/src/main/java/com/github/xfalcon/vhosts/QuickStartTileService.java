package com.github.xfalcon.vhosts;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import com.github.xfalcon.vhosts.data.HostsDatabase;
import com.github.xfalcon.vhosts.vservice.VhostsService;

@TargetApi(Build.VERSION_CODES.N)
public class QuickStartTileService extends TileService {
    @Override
    public void onClick() {
        if (VhostsService.isRunning()) {
            VhostsService.stopVService(this);
            updateTile(Tile.STATE_INACTIVE);
            return;
        }
        if (HostsDatabase.getInstance(this).getEnabledCount() == 0) {
            openPermissionActivity();
            updateTile(Tile.STATE_INACTIVE);
            return;
        }
        if (VhostsService.startVService(this)) {
            updateTile(Tile.STATE_ACTIVE);
        } else {
            openPermissionActivity();
            updateTile(Tile.STATE_INACTIVE);
        }
    }

    @Override
    public void onStartListening() {
        updateTile(VhostsService.isRunning() ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
    }

    private void updateTile(int state) {
        Tile tile = getQsTile();
        if (tile != null) {
            tile.setState(state);
            tile.updateTile();
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private void openPermissionActivity() {
        Intent intent = new Intent(this, VhostsActivity.class)
                .putExtra(VhostsActivity.EXTRA_START_VPN, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            PendingIntent pendingIntent = PendingIntent.getActivity(
                    this,
                    1,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );
            startActivityAndCollapse(pendingIntent);
        } else {
            startActivityAndCollapse(intent);
        }
    }
}
