package com.github.xfalcon.vhosts;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import com.github.xfalcon.vhosts.core.VpnStatus;
import com.github.xfalcon.vhosts.vservice.VhostsService;

@TargetApi(Build.VERSION_CODES.N)
public class QuickStartTileService extends TileService {
    @Override
    public void onClick() {
        VpnStatus status = VhostsService.getStatus();
        if (status.isRunning() || status.state == VpnStatus.State.STARTING
                || status.state == VpnStatus.State.PREPARING) {
            VhostsService.stopVService(this);
            updateTile(Tile.STATE_INACTIVE);
            return;
        }
        openControlActivity();
        updateTile(Tile.STATE_INACTIVE);
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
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
    private void openControlActivity() {
        Intent intent = new Intent(this, VpnControlActivity.class)
                .setAction(VpnControlActivity.ACTION_START)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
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
