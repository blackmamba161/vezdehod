package local.blackmamba.vpn;

public final class ProbeTraceTest {
 static void expect(String actual,String expected){if(!java.util.Objects.equals(actual,expected))throw new AssertionError(actual+" != "+expected);}
 public static void main(String[] args){
  String id="n0123456789abcdef01234567",hash=Integer.toHexString(id.hashCode());
  ProbeTrace.Classifier trace=new ProbeTrace.Classifier("__single");
  expect(trace.classify("2026/12/01 21:00:00 [Info] [123] app/dispatcher: taking detour ["+id+"] for [tcp:example.invalid:443]"),null);
  expect(trace.classify("[Info] [123] app/proxyman/outbound: failed to process outbound traffic > proxy/vless/outbound: failed to find an available destination > dial tcp 192.0.2.1:443: connect: connection refused"),hash+" stage=outbound-dial reason=refused");
  expect(trace.classify("[Info] [124] app/proxyman/inbound: connection ends > proxy/socks: failed to read request > EOF"),null);
  expect(trace.classify("[Info] [124] app/proxyman/inbound: connection ends > proxy/socks: failed to read request > connection reset by peer"),"unknown stage=local-socks reason=reset");
  expect(trace.classify("[Info] [125] dial tcp 192.0.2.1:443: connection refused"),"unknown stage=unclassified reason=refused");
  expect(new ProbeTrace.Classifier(id).classify("[Info] [126] app/proxyman/outbound: failed to process outbound traffic > x509: certificate signed by unknown authority"),hash+" stage=outbound reason=certificate-untrusted");
  System.out.println("PASS probe trace session attribution, fixed categories and redaction");
 }
}
