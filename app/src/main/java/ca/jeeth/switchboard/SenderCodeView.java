package ca.jeeth.switchboard;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.util.AttributeSet;
import android.widget.ImageView;
import com.google.zxing.common.BitMatrix;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Collections;

/** Renders the same sender address in the lobby, player and playlist drawer. */
public final class SenderCodeView extends ImageView {
    SenderCodeView(Context context) {
        this(context, null);
    }

    public SenderCodeView(Context context, AttributeSet attributes) {
        super(context, attributes);
        setScaleType(ScaleType.FIT_CENTER);
        setContentDescription("Scan to open the Switchboard sender");
        setFocusable(false);
        setVisibility(GONE);
    }

    void showAddress(String address) {
        setVisibility(GONE);
        if (address.isEmpty()) return;
        try {
            BitMatrix code = SenderQr.encode(address, 480);
            int size = code.getWidth();
            int[] pixels = new int[size * size];
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) pixels[y * size + x] = code.get(x, y) ? 0xff000000 : 0xffffffff;
            }
            setImageBitmap(Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888));
            setVisibility(VISIBLE);
        } catch (Exception invalid) {
            setImageDrawable(null);
        }
    }

    static String address(Context context, int port) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        LinkProperties link = manager.getLinkProperties(manager.getActiveNetwork());
        if (link != null) {
            for (LinkAddress address : link.getLinkAddresses()) {
                InetAddress ip = address.getAddress();
                if (ip instanceof Inet4Address && ip.isSiteLocalAddress()) return url(ip, port);
            }
        }
        try {
            for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!network.isUp() || network.isLoopback()) continue;
                for (InetAddress ip : Collections.list(network.getInetAddresses())) {
                    if (ip instanceof Inet4Address && ip.isSiteLocalAddress()) return url(ip, port);
                }
            }
        } catch (SocketException unavailable) {
            return "";
        }
        return "";
    }
    private static String url(InetAddress ip, int port) {
        return "http://" + ip.getHostAddress() + ":" + port + "/";
    }
}
