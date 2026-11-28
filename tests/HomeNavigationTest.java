package ca.jeeth.switchboard;

public final class HomeNavigationTest {
    private static void check(boolean pass,String reason){if(!pass)throw new AssertionError(reason);}
    public static void main(String[] args){
        check(HomeNavigation.next(0,0)==11,"Startup Left must choose HDMI 2");
        check(HomeNavigation.next(0,1)==100,"Startup Right must choose first app");
        check(HomeNavigation.next(0,2)==1,"Startup Up must choose recent app");
        check(HomeNavigation.next(0,3)==HomeNavigation.PLAYLISTS,"Startup Down must choose playlists");
        check(HomeNavigation.next(11,2)==10&&HomeNavigation.next(11,3)==12,"HDMI 1/3 must flank HDMI 2");
        check(HomeNavigation.next(10,1)==0&&HomeNavigation.next(12,1)==0,"Inputs must return to center");
        for(int i=100;i<116;i++){
            if((i-100)%4>0)check(HomeNavigation.next(HomeNavigation.next(i,0),1)==i,"Horizontal grid navigation must be reversible");
            if(i<112)check(HomeNavigation.next(HomeNavigation.next(i,3),2)==i,"Vertical grid navigation must be reversible");
        }
        check(HomeNavigation.next(100,0)==0,"Left edge must reach center");
        check(HomeNavigation.next(100,2)==1,"Top edge must reach recent app");
        check(HomeNavigation.next(115,3)==2,"Bottom edge must reach settings");
        check(HomeNavigation.next(HomeNavigation.next(0,2),2)==200,"Two Up presses must enter Continue Watching");
        check(HomeNavigation.next(200,1)==201&&HomeNavigation.next(201,0)==200,"Watch row must navigate horizontally");
        check(HomeNavigation.next(200,0)==200&&HomeNavigation.next(203,1)==203,"Row edges must remain contained");
        for(int i=200;i<204;i++)check(HomeNavigation.next(i,3)==1,"Down from any watch item must return to the recent app");
        check(HomeNavigation.next(HomeNavigation.INPUT+2,HomeNavigation.DOWN)==HomeNavigation.STREAMING,"Streaming must be below HDMI3");
        check(HomeNavigation.next(HomeNavigation.STREAMING,HomeNavigation.UP)==HomeNavigation.INPUT+2,"Up from Streaming returns to HDMI3");
        check(HomeNavigation.next(HomeNavigation.STREAMING,HomeNavigation.RIGHT)==HomeNavigation.HUB,"Streaming returns to center");
        check(HomeNavigation.next(HomeNavigation.STREAMING,HomeNavigation.DOWN)==HomeNavigation.SETTINGS,"Streaming reaches settings");
        check(HomeNavigation.next(HomeNavigation.SETTINGS,HomeNavigation.LEFT)==HomeNavigation.STREAMING,"Settings reaches Streaming");
        check(HomeNavigation.next(HomeNavigation.PLAYLISTS,HomeNavigation.DOWN)==HomeNavigation.SETTINGS,"Playlists reaches settings");
        check(HomeNavigation.next(HomeNavigation.SETTINGS,HomeNavigation.UP)==HomeNavigation.PLAYLISTS,"Settings reaches playlists");
        System.out.println("Home navigation: startup directions, input rail and all 16 grid cells pass");
    }
}
