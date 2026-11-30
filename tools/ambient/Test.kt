import ambient.Commitment
fun main() {
 val c = Commitment()
 check(!c.wake("GPT", false)); c.append("ignored"); check(c.snapshot().isEmpty())
 check(c.wake("Claude", true)); c.append("hello"); check(!c.wake("GPT", true))
 check(c.authorize(false,true,false)==null); check(c.authorize(true,false,false)==null); check(c.authorize(true,true,true)==null)
 val s=c.authorize(true,true,false)!!; check(s.recipient=="Claude" && s.text=="hello")
 check(c.authorize(true,true,false)==null); check(!c.cancel()); check(!c.acknowledge(s.id+1)); check(c.snapshot()=="hello")
 check(c.acknowledge(s.id)); check(c.snapshot().isEmpty()); check(c.wake("GPT",true)); c.append("next"); check(c.cancel()); check(c.snapshot().isEmpty())
 println("All commitment checks passed")
}
