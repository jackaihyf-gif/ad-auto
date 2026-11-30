"""Check VPN consent, app scope, UDP/TCP DNS and stop/restart on a dedicated Android 14 emulator."""
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

app = "com.wisight.adauto.hongguo"
target = "com.phoenix.read"
control = "dev.adauto.control"
adb = [os.environ.get("ADB", "adb")]
if os.environ.get("ANDROID_SERIAL"):
    adb += ["-s", os.environ["ANDROID_SERIAL"]]

def shell(*args, check=True):
    return subprocess.run(adb+["shell",*args],capture_output=True,text=True,encoding="utf8",
                          errors="replace",check=check,timeout=15).stdout.strip()

def wait_for(fn, what, seconds=30):
    end=time.monotonic()+seconds
    while time.monotonic()<end:
        result=fn()
        if result:
            return result
        time.sleep(.5)
    raise RuntimeError("Timed out: "+what)

def node(resource):
    path="/data/local/tmp/adauto-dns-layout.xml"
    if "dumped to:" not in shell("uiautomator","dump",path,check=False):
        return None
    root=ET.fromstring(shell("cat",path))
    return next((n.attrib for n in root.iter("node") if n.get("resource-id")==resource),None)

def tap(resource):
    match=wait_for(lambda:node(resource),resource)
    x1,y1,x2,y2=map(int,re.findall(r"\d+",match["bounds"]))
    shell("input","tap",str((x1+x2)//2),str((y1+y2)//2))

def settings():
    shell("am","start","-W","-n",app+"/com.wisight.adauto.MainActivity")

def target_in_front():
    lines=shell("dumpsys","activity","activities").splitlines()
    return any(("topResumedActivity=" in line or "mResumedActivity:" in line) and
               target+"/dev.adauto.fixture" in line for line in lines)

def probe(pkg, label):
    shell("run-as",pkg,"rm","-f","files/dns-"+label)
    shell("am","start","-S","-W","-n",pkg+"/dev.adauto.fixture.FixtureActivity","--es","dns_probe",label)
    def result():
        s=shell("run-as",pkg,"cat","files/dns-"+label,check=False)
        return s if s.startswith(("vpn=","ERROR")) else None
    value=wait_for(result,label,40)
    print(pkg,label,value,flush=True)
    if value.startswith("ERROR"):
        raise RuntimeError(value)
    return dict(field.split("=") for field in value.split())

def counts():
    match=wait_for(lambda:node(app+":id/tvDnsStatus"),"DNS counters")
    values=re.findall(r"(\d+)\s*/\s*(\d+)",match["text"])
    if not values: raise RuntimeError("Expected running service: "+match["text"])
    return tuple(map(int,values[0]))

def check_auto_skip_with_vpn():
    service=app+"/com.wisight.adauto.service.AdSkipAccessibilityService"
    saved=shell("settings","get","secure","enabled_accessibility_services")
    services=[] if saved in ("","null") else saved.split(":")
    enabled=shell("settings","get","secure","accessibility_enabled")
    try:
        if service not in services:
            shell("settings","put","secure","enabled_accessibility_services",":".join(services+[service]))
        shell("settings","put","secure","accessibility_enabled","1")
        for pkg in (target,control):
            shell("am","force-stop",pkg)
            shell("run-as",pkg,"rm","-f","shared_prefs/results.xml")
            shell("am","start","-W","-n",pkg+"/dev.adauto.fixture.FixtureActivity")
            def clicked():
                return 'name="clicked" value="true"' in shell("run-as",pkg,"cat","shared_prefs/results.xml",check=False)
            if pkg==target:
                wait_for(clicked,"automatic click with DNS VPN enabled",40)
            else:
                time.sleep(5)
                assert not clicked(),"auto skip operated outside Hongguo"
    finally:
        if saved in ("","null"):
            shell("settings","delete","secure","enabled_accessibility_services")
        else:
            shell("settings","put","secure","enabled_accessibility_services",saved)
        if enabled not in ("","null"):
            shell("settings","put","secure","accessibility_enabled",enabled)

def run():
    if "emulator" not in shell("getprop","ro.build.characteristics") and shell("getprop","ro.kernel.qemu")!="1":
        raise RuntimeError("Use an isolated emulator.")
    shell("am","force-stop",app)
    before=probe(target,"before")
    assert before["vpn"]=="false" and before["allow"]=="0",before
    # Exercise Android's real consent flow. Never grant this app-op on a user's phone.
    shell("appops","set",app,"ACTIVATE_VPN","default")
    settings()
    tap(app+":id/btnDns")
    tap("android:id/button2")
    assert node(app+":id/btnStopDns") is None,"VPN running after consent was declined"
    tap(app+":id/btnDns")
    tap("android:id/button1")
    wait_for(target_in_front,"automatic launch of target")
    on=probe(target,"on")
    # Older Android can report the physical active Network even for an included UID.
    # The target's actual system lookup, TCP route and counter changes are checked on all SDKs.
    if int(shell("getprop","ro.build.version.sdk")) >= 29:
        assert on["vpn"]=="true",on
    assert (on["allow"],on["ad"],on["tcp"])==("0","3","3"),on
    settings()
    blocked,total=counts()
    assert blocked>=2 and total>blocked,(blocked,total)
    outside=probe(control,"control")
    assert outside["vpn"]=="false" and outside["allow"]=="0" and outside["ad"]==before["ad"],outside
    settings()
    assert counts()==(blocked,total),"control UID changed target's counters"
    check_auto_skip_with_vpn()
    settings()
    counts()
    tap(app+":id/btnStopDns")
    wait_for(lambda: "未开启" in (node(app+":id/tvDnsStatus") or {}).get("text",""), "tunnel stopped")
    after=probe(target,"after")
    assert after["vpn"]=="false" and after["allow"]=="0" and after["ad"]==before["ad"],after
    settings()
    tap(app+":id/btnDns")
    wait_for(target_in_front,"launch after restart")
    again=probe(target,"on")
    assert again==on,again
    settings()
    tap(app+":id/btnStopDns")
    print("PASS: consent/cancel, one-tap launch, target-only system DNS, TCP, stop and restart",flush=True)

if __name__=="__main__":
    run()
