package ca.jeeth.switchboard;

import androidx.media3.exoplayer.hls.playlist.*;
import androidx.media3.exoplayer.upstream.ParsingLoadable;
import ca.jeeth.switchboard.cast.TwitchAdFilter;
import java.io.*;
import java.nio.charset.StandardCharsets;

@androidx.media3.common.util.UnstableApi
final class TwitchPlaylistParser implements HlsPlaylistParserFactory {
    private final HlsPlaylistParserFactory delegate=new DefaultHlsPlaylistParserFactory();
    public ParsingLoadable.Parser<HlsPlaylist> createPlaylistParser(){return wrap(delegate.createPlaylistParser());}
    public ParsingLoadable.Parser<HlsPlaylist> createPlaylistParser(HlsMultivariantPlaylist master,HlsMediaPlaylist previous){return wrap(delegate.createPlaylistParser(master,previous));}
    private ParsingLoadable.Parser<HlsPlaylist> wrap(ParsingLoadable.Parser<HlsPlaylist> parser){return (uri,input)->{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] buffer=new byte[4096];int n;
        while((n=input.read(buffer))!=-1){if(bytes.size()+n>2097152)throw new IOException("Playlist too large");bytes.write(buffer,0,n);}
        String filtered=TwitchAdFilter.filter(bytes.toString("UTF-8"));
        return parser.parse(uri,new ByteArrayInputStream(filtered.getBytes(StandardCharsets.UTF_8)));
    };}
}
