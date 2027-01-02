import os, re, subprocess, time, xml.etree.ElementTree as ET
from pathlib import Path
PKG = "com.abukaiser.akacam"
OUT = Path("qa-results")
OUT.mkdir(exist_ok=True)

def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=45).decode(errors="replace").strip()

def wait(fn, label, seconds=65):
    start = time.monotonic()
    while time.monotonic() - start < seconds:
        try:
            if result := fn():
                print(f"PASS: {label} ({time.monotonic()-start:.1f}s)", flush=True)
                return result
        except (subprocess.SubprocessError, ET.ParseError):
            pass
        time.sleep(1)
    raise AssertionError("Timeout: "+label)

def ui():
    adb("shell","uiautomator","dump","/sdcard/qa.xml")
    xml=adb("shell","cat","/sdcard/qa.xml")
    (OUT/"ui.xml").write_text(xml)
    return list(ET.fromstring(xml).iter("node"))

def find(label, exact=True):
    for n in ui():
        if n.get("enabled") != "true": continue
        if any((v==label if exact else label in v) for v in (n.get("text",""),n.get("content-desc",""))):
            return n
    return None

def tap_node(n):
    x1,y1,x2,y2=map(int,re.findall(r"\d+",n.get("bounds")))
    x,y=(x1+x2)//2,(y1+y2)//2
    adb("shell","input","tap",str(x),str(y))
    return x,y

def tap(label, exact=True):
    return tap_node(wait(lambda:find(label, exact),label))

def photos():
    data=adb("shell","content","query","--uri","content://media/external/images/media","--projection","_id:_display_name")
    return set(re.findall(r"_display_name=(AKA_[^\s,]+)",data))

def screenshot(name):
    p=OUT/name
    with p.open("wb") as f: subprocess.run(["adb","exec-out","screencap","-p"],stdout=f,check=True)
    return p

def capture(label):
    before=photos()
    start=time.monotonic()
    tap("Take photo")
    added=wait(lambda:photos()-before,label+" saved JPEG",90)
    print(f"Capture/save elapsed {time.monotonic()-start:.1f}s: {added}",flush=True)

adb("shell","am","start","-n",PKG+"/.MainActivity")
wait(lambda:find("Take photo"),"App launches and shutter is visible")
capture("Rear")
tap("Switch camera")
time.sleep(4)
capture("Front")
tap("Open gallery")
wait(lambda:find("2 captures"),"Two captures listed")
screenshot("gallery.png")
# Pick the first clickable square tile (the grid has no content descriptions).
def first_tile():
    candidates=[]
    for n in ui():
        if n.get("clickable")!="true" or n.get("enabled")!="true": continue
        if n.get("text") or n.get("content-desc"): continue
        x1,y1,x2,y2=map(int,re.findall(r"\d+",n.get("bounds","")))
        w,h=x2-x1,y2-y1
        if w>100 and .85<h/w<1.15: candidates.append((y1,x1,n))
    return min(candidates,key=lambda v:v[:2])[2] if candidates else None
tap_node(wait(first_tile,"Photo tile is selectable"))
view=wait(lambda:find("Photo preview.",False),"Zoomable viewer loaded")
x1,y1,x2,y2=map(int,re.findall(r"\d+",view.get("bounds")))
x,y=(x1+x2)//2,(y1+y2)//2
screenshot("zoom-before.png")
adb("shell",f"input tap {x} {y}; input tap {x} {y}")
time.sleep(1)
screenshot("zoom-after.png")
# A screenshot comparison of the view area demonstrates that the rendered
# preview changes. It does not certify exact zoom factor or pinch behavior.
try:
    from PIL import Image, ImageChops
    area=(x1+10,y1+10,x2-10,y2-10)
    a=Image.open(OUT/"zoom-before.png").convert("RGB").crop(area)
    b=Image.open(OUT/"zoom-after.png").convert("RGB").crop(area)
    assert ImageChops.difference(a,b).getbbox(), "Double tap did not change preview"
    print("PASS: double tap changes rendered photo",flush=True)
except ImportError:
    print("Double-tap screenshots collected; visual comparison pending",flush=True)
adb("shell","input","keyevent","4")
wait(lambda:find("2 captures"),"Return to gallery")
tap("Select")
tap("Select all")
wait(lambda:find("2 selected"),"Multi-select")
tap("Delete")
wait(lambda:find("Delete 2 item(s)?"),"Delete confirmation")
# Dialog confirm button is last matching text, not the underlying toolbar.
nodes=[n for n in ui() if n.get("text")=="Delete" and n.get("enabled")=="true"]
tap_node(nodes[-1])
wait(lambda:not photos(),"Both test photos deleted")
print("PASS: Complete camera / gallery smoke path",flush=True)
