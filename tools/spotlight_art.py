"""Original moving-head fixture, shaft and projected iris. Rebuild with Pillow."""
from pathlib import Path
import json, math, random
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[1]/"client/src/main/resources/assets/cloudvinyl"
def save(path, value):
    f=ROOT/path
    f.parent.mkdir(parents=True,exist_ok=True)
    if isinstance(value,Image.Image): value.save(f)
    else: f.write_text(json.dumps(value,ensure_ascii=False,indent=2)+"\n",encoding="utf8")

def tile(seed,style):
    rand=random.Random(seed)
    palettes=[
        ['#31353b','#373c43','#35393d','#434752'],
        ['#2b343d','#36404a','#374352','#303b48'],
        ['#bb7141','#bd8050','#ad6b44','#b7724a'],
        ['#202b33','#29343e','#2a3642','#27343c']]
    im=Image.new("RGBA",(16,16))
    d=ImageDraw.Draw(im)
    for y in range(16):
        for x in range(16): d.point((x,y),rand.choice(palettes[style]))
    d.rectangle((0,0,15,15),outline="#19232a")
    d.line((1,14,1,1,14,1),fill="#596572" if style!=2 else "#fac476")
    d.line((2,14,14,14,14,2),fill="#21272c" if style!=2 else "#804631")
    if style==1:
        for x in range(4,13,3):
            d.rectangle((x,4,x+1,10),fill="#1b252d")
            d.line((x,11,x+1,11),fill="#5a676c")
        d.line((1,2,14,2),fill="#d28f58")
    if style==2:
        for a,b,r,col in [(7,7,5,"#855134"),(7,7,4,"#e4a160"),(7,7,3,"#464e53"),(7,7,2,"#273238")]:
            d.ellipse((a+1-r,b+1-r,a+r,b+r),fill=col)
        d.rectangle((5,7,10,8),fill="#646963")
    if style==3:
        for r,col in [(7,"#434b4e"),(6,"#171f27"),(5,"#677984"),(4,"#c2edf1"),(3,"#ebfeff")]:
            d.ellipse((8-r,8-r,7+r,7+r),fill=col)
        d.rectangle((5,4,6,5),fill="#ffffff")
    return im

def art():
    head=Image.new('RGBA',(64,16))
    for i,name in enumerate(('base','vents','pivot','lens')):
        im=tile(437+i,i)
        head.paste(im,(16*i,0))
        save('textures/block/spotlight_'+name+'.png',im)
    save('textures/entity/spotlight.png',head)
    for lit in (False,True):
        im=tile(813,0);d=ImageDraw.Draw(im)
        d.rectangle((3,6,12,9),fill="#162025")
        d.rectangle((4,7,7,8),fill="#f6b263" if lit else "#744337")
        d.rectangle((9,7,11,8),fill="#72ffe5" if lit else "#485d68")
        save('textures/block/spotlight_indicator'+('_lit' if lit else '')+'.png',im)
    # Falloff is in texture space, so coarse projected geometry stays smooth.
    for beam in (True,False):
        n=128
        im=Image.new('RGBA',(n,n))
        for y in range(n):
            for x in range(n):
                u=2*(x+.5)/n-1
                v=2*(y+.5)/n-1
                if beam:
                    r=abs(u)
                    # Radial falloff integrated through five moving depth slices.
                    # The height axis tiles without a seam, independent of frame rate.
                    falloff=(.44*math.exp(-3.55*r*r)+.56*math.exp(-18*r*r))*min(1,(1-r)*4)
                    mist=.9+.046*math.sin(3*math.pi*v+3*u)+.03*math.cos(7*math.pi*v-8*u)+.024*math.sin(13*math.pi*v+5*u)
                    a=falloff*mist
                else:
                    r=math.hypot(u,v)
                    edge=min(1,max(0,(1-r)*3.5))
                    a=(.47*math.exp(-3.5*r*r)+.52*math.exp(-11*r*r)+.21*math.exp(-96*(r-.34)**2))*edge
                im.putpixel((x,y),(255,255,255,round(a*255)))
        save('textures/entity/'+('shaft' if beam else 'pool')+'.png',im)

    for texture in ("shaft","pool","mist","glow"):
        save("textures/entity/"+texture+".png.mcmeta",dict(texture=dict(blur=True,clamp=texture!="shaft")))
    # Soft scattering around a lens and end-on slices through the fog.
    for label in ("mist","glow"):
        im=Image.new("RGBA",(128,128))
        for y in range(128):
            for x in range(128):
                r=math.hypot((x-63.5)/64,(y-63.5)/64)
                edge=min(1,max(0,(1-r)*4))
                a=.53*math.exp(-3.9*r*r)+.47*math.exp(-18*r*r) if label=="mist" else .43*math.exp(-5*r*r)+.57*math.exp(-62*r*r)
                im.putpixel((x,y),(255,255,255,round(255*a*edge)))
        save("textures/entity/"+label+".png",im)

def part(a,b,tex,cap=None):
    return {"from":a,"to":b,"faces":{f:{"texture":"#"+(cap if cap and f=="up" else tex),"uv":[0,0,16,16]} for f in ("up","down","north","south","east","west")}}
def models():
    prefix="cloudvinyl:block/spotlight"
    textures={s:prefix+'_'+s for s in ('base','pivot','lens','vents','indicator')}
    textures['particle']='#base'
    base=[part([1,0,1],[15,2,15],'indicator','base'),part([3,2,3],[13,3,13],'base')]
    for x in (1.2,13):
        for z in (1.2,13):
            base.append(part([x,2,z],[x+1.8,2.48,z+1.8],'pivot'))
    for suffix in ('','_lit'):
        tex=dict(textures,indicator=textures['indicator']+suffix)
        save('models/block/spotlight'+suffix+'.json',dict(parent='minecraft:block/block',textures=tex,elements=base))
    # Placeable preview includes the lamp; the world uses an articulated renderer.
    head=[part([3,3,6],[13,5,10],'base'),part([3.65,5.5,4.25],[12.35,12,11.75],'vents'),
          part([4,12,4.5],[12,12.75,11.5],'pivot'),part([4.3,12.75,4.6],[11.7,14,11.4],'base','lens')]
    for x in (2,12.4):
        head += [part([x,4,6],[x+1.6,10.6,10],'base'),part([x-.25,7.7,6.5],[x+1.85,10.7,9.5],'pivot')]
    save('models/item/spotlight.json',dict(parent="minecraft:block/block",textures=textures,elements=base+head,
        display={"gui":{"rotation":[52,219,0],"translation":[0,0,0],"scale":[.79,.79,.79]}}))
    save('items/spotlight.json',{"model":{"type":"minecraft:model","model":"cloudvinyl:item/spotlight"}})
    variants={}
    for side,x,y in [('up',0,0),('down',180,0),('north',90,0),('east',90,90),('south',90,180),('west',90,270)]:
        for lit in ('false','true'):
            variants[f'facing={side},lit={lit}']={"model":prefix+('_lit' if lit=='true' else ''),"x":x,"y":y}
    save('blockstates/spotlight.json',{"variants":variants})

if __name__=='__main__':
    art()
    models()
