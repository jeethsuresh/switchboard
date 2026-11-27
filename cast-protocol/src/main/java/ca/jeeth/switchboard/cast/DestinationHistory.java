package ca.jeeth.switchboard.cast;

import java.util.*;

/** Destination restoration only. Commands (send, pair, login) never enter history. */
public final class DestinationHistory {
    private final List<String> destinations = new ArrayList<>();
    private int index;
    public DestinationHistory(String initial) { destinations.add(initial); }
    public void visit(String route) {
        if (route.equals(current())) return;
        while (destinations.size() > index + 1) destinations.remove(destinations.size()-1);
        destinations.add(route);
        if (destinations.size() > 32) destinations.remove(0);
        index = destinations.size()-1;
    }
    public String current() { return destinations.get(index); }
    public boolean canBack() { return index > 0; }
    public boolean canForward() { return index < destinations.size()-1; }
    public String back() { if (canBack()) index--; return current(); }
    public String forward() { if (canForward()) index++; return current(); }
    public void clear(String route) { destinations.clear(); destinations.add(route); index=0; }
}
