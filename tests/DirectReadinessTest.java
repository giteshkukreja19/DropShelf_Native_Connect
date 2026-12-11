package com.boski.dropshelf.share;
import java.util.Set;
public final class DirectReadinessTest {
    private static void expect(DirectReadiness.Result result,DirectReadiness.Result expected){if(result!=expected)throw new AssertionError(result+" != "+expected);}
    public static void main(String[] args){
        DirectReadiness g=new DirectReadiness(1000);
        Set<String> a=Set.of("192.168.44.1/24"), b=Set.of("192.168.45.1/24"), none=Set.of();
        expect(g.observe(1000,none),DirectReadiness.Result.WAIT);
        expect(g.observe(2000,a),DirectReadiness.Result.WAIT);
        expect(g.observe(3000,a),DirectReadiness.Result.WAIT);
        expect(g.observe(3500,a),DirectReadiness.Result.READY);
        g=new DirectReadiness(0);
        expect(g.observe(2500,a),DirectReadiness.Result.WAIT);
        expect(g.observe(3000,b),DirectReadiness.Result.WAIT);
        expect(g.observe(3500,b),DirectReadiness.Result.WAIT);
        expect(g.observe(4000,b),DirectReadiness.Result.READY);
        g=new DirectReadiness(0);
        expect(g.observe(1000,a),DirectReadiness.Result.WAIT);
        expect(g.observe(2500,none),DirectReadiness.Result.WAIT);
        expect(g.observe(11999,none),DirectReadiness.Result.WAIT);
        expect(g.observe(12000,a),DirectReadiness.Result.TIMEOUT);
        System.out.println("Direct readiness policy passed");
    }
}
