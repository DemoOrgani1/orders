package works.weave.socks.orders.resources;

import java.util.List;

/** POST /returns/{id}/receive (staff): the socks (by itemId) that came back damaged and must not be restocked. */
public class ReceiveReturnRequest {
    public List<String> damaged;
}
