package sosync.emergency;

import java.util.List;

/**
 * Every emergency type implements this — the same runtime-polymorphism idea as the
 * original Emergency.Structure, now also deciding WHICH services get dispatched.
 */
public interface Structure {

    /** Stable id used by the API, e.g. "FIRE". */
    String code();

    String label();

    /** Short, calm sentence shown while help is on the way. */
    String tagline();

    List<String> toDo();

    List<String> notToDo();

    /** Services dispatched automatically, in priority order. */
    List<ServiceType> services();

    /** Recorded voice guide in web/audio. */
    String audio();
}
