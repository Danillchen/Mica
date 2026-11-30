import mica.network.*;
public class MobileTlsProbe {
    public static void main(String[] args) {
        MobileTls transport = new MobileTls(MobileTarget.Companion.real(true), 10000);
        try {
            transport.connect(new TransportListener() {
                public void binary(byte[] ignored) {}
                public void text(String ignored) {}
                public void failed(NetworkProblem category) {}
            });
        } catch (NetworkFailure failure) {
            System.out.println("category=" + failure.getProblem());
        } finally {
            transport.close();
            System.out.println("tcp=" + transport.getTcpEstablished() + " tls=" + transport.getTlsEstablished());
        }
    }
}
