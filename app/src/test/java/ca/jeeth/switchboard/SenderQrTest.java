package ca.jeeth.switchboard;

import com.google.zxing.*;
import com.google.zxing.common.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class SenderQrTest {
    @Test public void phoneCanDecodeTheExactSenderAddress() throws Exception {
        for(String url:new String[]{"http://192.168.1.123:8787/","http://10.0.0.2:8787/","http://[fd00::1]:8787/"}) {
            BitMatrix code=SenderQr.encode(url,384);int[] pixels=new int[code.getWidth()*code.getHeight()];
            for(int y=0;y<code.getHeight();y++)for(int x=0;x<code.getWidth();x++)pixels[y*code.getWidth()+x]=code.get(x,y)?0xff000000:0xffffffff;
            BinaryBitmap image=new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(code.getWidth(),code.getHeight(),pixels)));
            assertEquals(url,new MultiFormatReader().decode(image).getText());
        }
    }
    @Test public void pairingSecretsCannotBeEncodedInTheQr() throws Exception {
        for(String url:new String[]{"http://192.168.1.2:8787/?pin=123456","http://192.168.1.2:8787/#token","http://192.168.1.2:8787/v1/pair"}) {
            try {SenderQr.encode(url,384);fail("Unexpected secret/path in QR");}catch(IllegalArgumentException expected){}
        }
    }
}
