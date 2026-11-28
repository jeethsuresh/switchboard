package ca.jeeth.switchboard;

import ca.jeeth.switchboard.cast.MediaUrl;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.net.URI;
import java.util.*;

/** The QR contains only the local sender address, never a PIN or paired-device token. */
final class SenderQr {
    static BitMatrix encode(String address,int size) throws WriterException {
        URI url=URI.create(MediaUrl.require(address));
        if(!"http".equals(url.getScheme())||!(url.getPath().isEmpty()||url.getPath().equals("/"))
                ||url.getQuery()!=null||url.getFragment()!=null||size<128||size>1024)
            throw new IllegalArgumentException("QR requires a receiver address");
        Map<EncodeHintType,Object> hints=new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.ERROR_CORRECTION,ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.MARGIN,4);
        return new QRCodeWriter().encode(url.toString(),BarcodeFormat.QR_CODE,size,size,hints);
    }
}
