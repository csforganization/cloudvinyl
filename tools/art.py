"""Rebuild CloudVinyl's original pixel art. Run with Python 3 and Pillow from the project root."""
from PIL import Image, ImageDraw, ImageColor
from pathlib import Path
import math, random, json
R=Path('client/src/main/resources')
S=Path('server/src/main/resources')
A=R/'assets/cloudvinyl'
T=A/'textures'
def png(im,p):
    p.parent.mkdir(parents=True,exist_ok=True)
    im.save(p)
def write(p,data):
    p.parent.mkdir(parents=True,exist_ok=True)
    p.write_text(json.dumps(data,ensure_ascii=False,indent=2)+'\n',encoding='utf-8',newline='\n')
def rgba(value): return ImageColor.getrgb('#'+value)+(255,)
def vinyl(gold=False,blank=False,phase=0):
    im=Image.new('RGBA',(32,32))
    hole=Image.new('RGBA',im.size)
    colors=['171a25','212630','2c303d','353947','4b5260','68717c']
    for y in range(32):
        for x in range(32):
            u,v=x-15.5,y-15.5
            r=math.sqrt(u*u+v*v); a=math.atan2(v,u)
            if r>15.55 or r<1.2: continue
            light=math.sin(2*a+.5+phase)
            if r>14.5: color='402318' if gold else '0c0d19'
            elif r>13.1 and gold: color=['ba6a28','eead46','ffde80','fff3aa'][min(3,int((light+1)*2))]
            elif r>6:
                i=(int(r*1.4)%2) + int(light>.3)+int(light>.72)+int(light>.94)*2
                color=colors[i]
                if blank: color=['303147','42465b','545e6f','677587','8d9ba4','b9cbc9'][i]
            elif r>5: color='fdd473' if gold else '10121b'
            elif r<2.1: color='181724'
            elif blank: color='d7ded8' if v<0 else 'b5bfbe'
            else:
                color='ffffff' if v<0 else 'c2c3cf'
                hole.putpixel((x,y),rgba(color))
                continue
            im.putpixel((x,y),rgba(color))
    d=ImageDraw.Draw(im)
    if gold:
        for x,y in [(6,6),(26,21)]:
            d.line((x-2,y,x+2,y),'#fff3a6');d.line((x,y-2,x,y+2),'#fff3a6');d.point((x,y),'white')
    return im,hole
for name in ['record','collector','blank_record']:
    b,h=vinyl(name=='collector',name=='blank_record')
    png(b,T/f'item/{name}.png')
    tex={'layer0':f'cloudvinyl:item/{name}'}
    model={'type':'minecraft:model','model':f'cloudvinyl:item/{name}'}
    if name!='blank_record':
        png(h,T/'item/label.png')
        tex['layer1']='cloudvinyl:item/label'
        model['tints']=[{'type':'minecraft:constant','value':-1},{'type':'minecraft:custom_model_data','index':0,'default':7653074}]
    write(A/f'models/item/{name}.json',{'parent':'minecraft:item/generated','textures':tex})
    write(A/f'items/{name}.json',{'model':model})
# Keep the blank disc's pale centre. Two lilac links identify a receiver
# even at the default 16 px inventory scale.
link=Image.new('RGBA',(32,32))
brush=ImageDraw.Draw(link)
for y,row in enumerate(['   dddd ','  d+++#d','  d#dd#d',' dd#dd#d','d+#dd#d ','d#dd#dd ','d#dd#d  ','d#++d   ',' ddd    ']):
    for x,pixel in enumerate(row):
        if pixel!=' ':
            brush.rectangle((16+2*x,2*y,17+2*x,2*y+1),{'d':'#2c184d','#':'#b384ff','+':'#efe4ff'}[pixel])
png(link,T/'item/receiver.png')
write(A/'models/item/receiver.json',{'parent':'minecraft:item/generated','textures':{
    'layer0':'cloudvinyl:item/blank_record','layer1':'cloudvinyl:item/receiver'}})
write(A/'items/receiver.json',{'model':{'type':'minecraft:model','model':'cloudvinyl:item/receiver'}})
# A two-pixel grid keeps the little brass crown legible in 16 px slots.
crown=Image.new('RGBA',(32,32))
brush=ImageDraw.Draw(crown)
for y,row in enumerate(['   d   ','d d+d d','+d+#+d+','+#####+','d#####d','d+++++d',' ddddd ']):
    for x,p in enumerate(row):
        if p!=' ':
            brush.rectangle((18+2*x,2*y,19+2*x,2*y+1),{'d':'#402123','#':'#e59b35','+':'#fff1a1'}[p])
png(crown,T/'item/master.png')
for name in ('record','collector'):
    model=json.loads((A/f'models/item/{name}.json').read_text())
    model['textures']['layer2']='cloudvinyl:item/master'
    write(A/f'models/item/{name}_master.json',model)
    entry=json.loads((A/f'items/{name}.json').read_text())
    entry['model']['model']+='_master'
    entry['model']['tints'].append({'type':'minecraft:constant','value':-1})
    write(A/f'items/{name}_master.json',entry)
def cloud(d,x,y,c,shadow):
    for off,color in [(1,shadow),(0,c)]:
        for l,t,r,b in [(0,4,16,6),(1,3,15,6),(4,1,10,4),(5,0,9,4),(11,2,13,4)]:
            d.rectangle((x+l,y+t+off,x+r,y+b+off),color)
logo,h=vinyl(True)
tint=Image.new('RGBA',logo.size,'#47c1ad')
logo.paste(tint,mask=h.getchannel('A'))
cloud(ImageDraw.Draw(logo),0,21,'#fff2ca','#4fb8b2')
png(logo.resize((128,128),Image.Resampling.NEAREST),A/'icon.png')
png(logo,T/'gui/logo.png')
# A small collection of sleeves for missing covers, no network assets in the jar.
for i,pal in enumerate([
    '243756 458b9b 77c5b6 fde6a1 41647a 203b4c 162638',
    '552c49 a6444b f08b53 fff4a8 9d4852 603450 36253b',
    '2f2960 7366ad d993bc ffe6cb 705386 433966 292647',
    '1a3942 377265 83b483 ffe692 3d7167 23494e 15303a',
    '2c3961 587aa0 87bad8 fff8da 4f6e90 2d4362 172744',
    '7e4b40 d27646 f0bc74 fde6b0 a95c36 663926 462732']):
    c=['#'+v for v in pal.split()]
    art=Image.new('RGB',(64,64),c[0]);d=ImageDraw.Draw(art);rng=random.Random(i)
    d.rectangle((0,11,63,23),c[1]);d.rectangle((0,24,63,45),c[2])
    for _ in range(36): d.point((rng.randint(0,63),rng.randint(0,19)),c[3])
    sx=40 if i%2==0 else 21
    d.ellipse((sx-10,12,sx+10,32),c[3])
    cloud(d,5,13,c[3],c[2]);cloud(d,45,25,c[3],c[2])
    for k in range(3):
        for x in range(64):
            y=int(29+8*k + 5*math.sin(x*.13+k*.91+i) + 4*math.cos(x*.07-k*2)+rng.randrange(-1,2))
            d.line((x,y,x,63),c[4+k])
    for x in [3,9,14,50,57,62]:
        y=rng.randrange(30,47)
        for n in range(4):
            for r in range(6):
                w=int((r+n)*.65);d.line((x-w,y+n*3+r,x+w,y+n*3+r),c[6])
        d.line((x,y,x,60),c[6])
    d.line((4,57,20,57),c[2],2);d.line((4,60,13,60),c[3])
    for x in range(47,61,2): d.line((x,59,x,59-rng.randint(1,5)),c[3])
    png(art,T/f'gui/sleeve{i}.png')
# A vanilla-scale rosewood case, copper latch and raised drive.
# Keep all pixels on the same 16-unit grid as neighbouring vanilla blocks.
PHASES=('empty','bound','working','ready')
def engraver(phase):
    working=phase=='working'
    occupied=working or phase=='ready'
    frames=16 if working else 1
    indicator={'empty':('49312b','694034'),'bound':('9c4829','efa249'),
        'working':('c55716','ffdb6f'),'ready':('29796c','7fe0a0')}[phase]
    front=Image.new('RGB',(16,16*frames))
    top=Image.new('RGB',front.size)
    for k in range(frames):
        side=Image.new('RGB',(16,16),'#37231b')
        d=ImageDraw.Draw(side)
        seed=random.Random(293)
        for y in range(1,15):
            for x in range(1,15):
                if x in (1,14) or y in (1,14): color=seed.choice(['805039','75462f','643d2b'])
                elif y<6: color=seed.choice(['78422a','894c32','955739'])
                elif x in (2,13) or y in (6,13):color='4c2b1e'
                elif y in (8,10,12):color='44261b' if x%2 else '543121'
                else:color='7d4930' if x%2 else '966043'
                d.point((x,y),'#'+color)
        d.line((1,1,14,1),'#996047')
        d.line((2,14,13,14),'#62402c')
        d.rectangle((2,2,13,5),'#4c3023')
        d.rectangle((3,2,12,4),'#a45033')
        d.line((3,2,12,2),'#d98357')
        d.point((3,3),'#bb6a45')
        d.point((12,2),'#ec9e75')
        d.rectangle((4,3,9,4),'#372822')
        d.line((4,4,9,4),'#643f2e')
        d.rectangle((11,3,12,4),'#'+indicator[0])
        d.line((11,3,12,3),'#'+indicator[1])
        if working:d.line((4,3,4+k*6//16,3),'#ffb849')
        if phase=='ready':d.line((4,3,9,3),'#79b77b')
        front.paste(side,(0,16*k))
        deck=Image.new('RGB',(16,16),'#332419')
        d=ImageDraw.Draw(deck)
        for y in range(1,15):
            for x in range(1,15):
                col=seed.choice(['7d482f','7a442d','885136','75412b'])
                if y in (1,14) or x in (1,14):col=seed.choice(['a26849','935739','6c402b'])
                d.point((x,y),'#'+col)
        d.line((2,2,13,2),'#592e20')
        d.line((2,3,2,12),'#683723')
        d.line((3,13,13,13),'#995737')
        for v in (2,13):
            for u in (2,13):d.point((u,v),'#c07149')
        # There is no disc on the idle drive.
        for v in range(2,14):
            for u in range(1,13):
                x,y=u-6.5,v-7.5
                r=math.hypot(x,y)
                if r>5.8:continue
                angle=math.atan2(y,x)-k*math.pi/8
                if r>=5.1:col='472a22' if y>0 else 'c47c57'
                elif not occupied:
                    col=('52342a' if r<4 else '6b4333') if v>=8 else ('633f32' if r<4 else '815038')
                    if r<2.5:col='392821'
                    if r<1:col='ac6844' if y>0 else 'da9065'
                else:
                    col='14131a' if r>=4.8 else ('24252e' if r<3.75 else '1f2028')
                    if math.cos(2*angle+.9)>.84 and r<4.8:col='565963' if r<3.75 else '414450'
                    if r<2.15:
                        col=('ddd6be' if y<0 else 'a4a19b') if working else ('70d3b1' if y<0 else '488f79')
                        if math.cos(angle)>.70:col='a49b85' if working else '346c64'
                    if r<.74:col='322820'
                d.point((u,v),'#'+col)
        d.rectangle((12,3,14,5),'#4a2d24')
        d.rectangle((12,3,13,4),'#bd6b49')
        d.point((12,3),'#e5966d')
        tip=10 if working and k<8 else 9 if working else 13
        d.line((13,5,tip,10,tip-1,11),'#463730',2)
        d.line((13,5,tip,10),'#b6afa1')
        d.rectangle((tip-1,10,tip,11),'#c57753')
        d.point((tip-1,10),'#f5b481')
        d.line((12,13,13,13),'#'+indicator[1])
        top.paste(deck,(0,k*16))
    for name,im in [('front',front),('deck',top)]:
        filename=T/f'block/engraver_{name}_{phase}.png'
        png(im,filename)
        if working:write(Path(str(filename)+'.mcmeta'),{'animation':{'frametime':2,'interpolate':False}})
    model='engraver' if phase=='empty' else 'engraver_'+phase
    tex={k:f'cloudvinyl:block/engraver_{k}_{phase}' for k in ('front','deck')}
    tex.update(side='minecraft:block/jukebox_side',particle='#side',rim='minecraft:block/cut_copper')
    # Carve the turntable a pixel below the rim. Use a raised platter and
    # spindle with a genuine edge above the surrounding work surface.
    elements=[]
    def add(a,b,faces):
        elements.append({'from':a,'to':b,'faces':{k:{'texture':'#'+v} for k,v in faces.items()}})
    sides=['north','east','south','west']
    add([0,0,0],[16,15,16],dict(north='front',east='side',south='side',west='side',down='side',up='deck'))
    for a,b in [([0,15,0],[16,16,1]),([0,15,15],[16,16,16]),([0,15,1],[1,16,15]),([15,15,1],[16,16,15])]:
        add(a,b,{**{f:'side' for f in sides},'up':'deck'})
    for a,b in [([4,15,2],[10,15.4,14]),([2,15,4],[4,15.4,12]),([10,15,4],[12,15.4,12]),
                ([1,15,6],[2,15.4,10]),([12,15,6],[13,15.4,10])]:
        add(a,[b[0],15.8 if occupied else b[1],b[2]],{**{f:'rim' for f in sides},'up':'deck'})
    add([12,15,3],[15,16,6],{**{f:'rim' for f in sides},'up':'deck'})
    write(A/f'models/block/{model}.json',{'parent':'minecraft:block/block','textures':tex,'elements':elements})
for phase in PHASES:engraver(phase)
# The game supplies the wood, grille, slot and particles. Each piece is flush
# with the original face, so no duplicate texture or overlapping geometry.
def collector_cabinet():
    im=Image.new('RGB',(64,64),'#764522')
    d=ImageDraw.Draw(im)
    rivet=['864f2b','cd9846','aa6f32','5c351e',
           'd39b46','ffe194','f2bf5e','a0662f',
           'ad7635','e9ab55','c38335','764625',
           '603920','99602c','794425','462719']
    for u in (1,14):
        for v in (1,14):
            for i,color in enumerate(rivet):
                d.point((4*u+i%4,4*v+i//4),'#'+color)
    # Half-pixel brass lip. The two-pixel black slit stays entirely vanilla.
    d.rectangle((26,10,37,53),'#935e2f')
    d.line((26,10,37,10),'#cd9448')
    d.line((27,11,36,11),'#a27238')
    d.line((26,52,37,52),'#b87a38')
    d.line((26,53,37,53),'#e8b464')
    for k,(highlight,shadow) in enumerate([('#be873f','#95612d'),('#d9a453','#ac7339'),
            ('#e5b660','#bb8545'),('#dbac59','#b07b38'),('#c58844','#9b6832')]):
        d.line((26,12+8*k,26,19+8*k),highlight)
        d.line((27,12+8*k,27,19+8*k),shadow)
        d.line((36,12+8*k,36,19+8*k),shadow)
        d.line((37,12+8*k,37,19+8*k),highlight)
    png(im,T/'block/collector_inlay.png')
    parts=[]
    def section(start,end,faces,texture):
        parts.append({'from':start,'to':end,
                      'faces':{name:{'texture':'#'+texture,'cullface':name} for name in faces.split()}})
    section([0,0,0],[16,16,16],'down','side')
    def sides(l,t,r,b,texture):
        section([l,16-b,0],[r,16-t,16],'north south',texture)
        section([0,16-b,l],[16,16-t,r],'west east',texture)
    for t,b in [(0,1),(2,14),(15,16)]:sides(0,t,16,b,'side')
    for t in (1,14):
        for l,r in [(0,1),(1,2),(2,14),(14,15),(15,16)]:
            sides(l,t,r,t+1,'brass' if l in (1,14) else 'side')
    for l,t,r,b,material in [(0,0,16,2.5,'top'),(0,2.5,6.5,13.5,'top'),(9.5,2.5,16,13.5,'top'),
                             (6.5,2.5,9.5,3,'brass'),(6.5,3,7,13,'brass'),(7,3,9,13,'top'),
                             (9,3,9.5,13,'brass'),(6.5,13,9.5,13.5,'brass'),(0,13.5,16,16,'top')]:
        section([l,0,t],[r,16,b],'up',material)
    write(A/'models/block/collector_jukebox.json',{
        'parent':'minecraft:block/jukebox',
        'textures':{'brass':'cloudvinyl:block/collector_inlay'},
        'elements':parts})
collector_cabinet()
write(A/'blockstates/engraver.json',{'variants':{
    f'facing={face},phase={phase}':{'model':'cloudvinyl:block/engraver'+('' if phase=='empty' else '_'+phase),'y':90*i}
    for i,face in enumerate(['north','east','south','west']) for phase in PHASES}})
write(A/'items/engraver.json',{'model':{'type':'minecraft:model','model':'cloudvinyl:block/engraver'}})
write(S/'data/cloudvinyl/loot_table/blocks/engraver.json',{'type':'minecraft:block','pools':[{'rolls':1,'conditions':[{'condition':'minecraft:survives_explosion'}],'entries':[{'type':'minecraft:item','name':'cloudvinyl:engraver'}]}]})
# Translation files are maintained in client/src/main/resources/assets/cloudvinyl/lang.
# Redrawing the artwork must leave optional integration strings untouched.

# Monochrome pixel glyphs. Each 12x12 cell is tinted by the current UI state.
glyphs = [
    'hot','new','rise','lists','star','leaf','settings','audio',
    'find','clear','prev','next','play','pause','stop','repeat',
    'mute','back','left','right','plus','check','lock','copy',
    'grid','shield','undo','erase','disc','alert','download','filter',
    'like','liked','clock','delete','locate','queue','enqueue','more']
sheet=Image.new('RGBA',(12*8,12*5))
for idx,name in enumerate(glyphs):
    icon=Image.new('RGBA',(12,12))
    pen=ImageDraw.Draw(icon)
    def line(*points,w=1,c='white'):pen.line(points,c,w)
    def rect(x,y,x2,y2,c='white'):pen.rectangle((x,y,x2,y2),c)
    def ring(x,y,x2,y2,w=1):pen.ellipse((x,y,x2,y2),outline='white',width=w)
    def fill(*points,c='white'):pen.polygon(points,fill=c)
    if name=='hot':
        fill((5,0),(8,3),(8,5),(10,4),(10,8),(8,10),(3,10),(1,8),(1,5),(3,6),(5,3))
        fill((5,5),(7,8),(7,10),(4,10),(4,8),c='#0000')
    elif name=='new':
        rect(3,2,9,3);rect(3,3,3,9);rect(9,3,9,8);rect(1,8,3,10);rect(7,7,9,9)
    elif name=='rise':
        line((1,9),(4,6),(6,8),(10,3),w=2);rect(6,2,10,3);rect(9,2,10,6)
    elif name=='lists':
        for y0 in (2,5,8):rect(1,y0,2,y0+1);rect(4,y0,10,y0+1)
    elif name=='star':
        fill((5,0),(7,4),(11,4),(8,7),(9,10),(5,8),(2,10),(3,7),(0,4),(4,4))
    elif name=='leaf':
        fill((10,1),(9,8),(7,10),(3,10),(1,8),(1,5),(3,3))
        line((2,9),(8,3),c='#0000');line((0,11),(2,9))
    elif name=='settings':
        for xx,yy in ((2,3),(5,7),(9,4)):
            line((xx,1),(xx,10));rect(xx-1,yy-1,xx+1,yy+1)
    elif name in ('audio','mute'):
        fill((1,4),(3,4),(5,2),(5,9),(3,7),(1,7))
        if name=='audio':
            line((7,4),(8,5),(8,6),(7,7));line((9,2),(11,4),(11,7),(9,9))
        else:line((7,4),(10,7));line((7,7),(10,4))
    elif name=='find':ring(1,1,8,8,2);line((7,7),(10,10),w=2)
    elif name=='clear':line((2,2),(9,9),w=2);line((9,2),(2,9),w=2)
    elif name in ('prev','next','play'):
        if name!='play':rect(9,2,10,9)
        fill((2 if name!='play' else 3,1),(2 if name!='play' else 3,10),(8 if name!='play' else 10,6),(8 if name!='play' else 10,5))
        if name=='prev': icon=icon.transpose(Image.Transpose.FLIP_LEFT_RIGHT)
    elif name=='pause':rect(2,2,4,9);rect(7,2,9,9)
    elif name=='stop':rect(2,2,9,9)
    elif name=='repeat':
        pen.arc((1,1,10,10),35,315,fill='white',width=2);fill((7,5),(10,5),(10,1))
    elif name in ('back','left','right'):
        line((7,2),(3,6),(7,10),w=2)
        if name=='back':rect(3,5,10,6)
        if name=='right':icon=icon.transpose(Image.Transpose.FLIP_LEFT_RIGHT)
    elif name=='plus':rect(1,5,10,6);rect(5,1,6,10)
    elif name=='check':line((1,6),(4,9),(10,2),w=2)
    elif name=='lock':ring(3,1,8,8,2);rect(2,5,9,10);rect(5,7,6,8,'#0000')
    elif name=='copy':
        pen.rectangle((1,3,7,10),outline='white');pen.rectangle((4,1,10,8),fill='#0000',outline='white')
    elif name=='grid':
        for iy in (1,5,9):
            for ix in (1,5,9):rect(ix,iy,ix+1,iy+1)
    elif name=='shield':
        fill((1,2),(5,1),(10,2),(10,7),(5,11),(1,7));line((5,2),(5,9),c='#0000')
    elif name=='undo':
        fill((0,4),(4,0),(4,7));line((3,4),(8,4),(10,6),(10,8),(8,10),(4,10),w=2)
    elif name=='erase':
        fill((1,7),(7,1),(11,5),(5,11));line((3,6),(6,9),c='#0000');rect(4,10,10,10)
    elif name=='disc':ring(0,0,11,11,2);ring(4,4,7,7,2)
    elif name=='alert':rect(5,1,6,6);rect(5,9,6,10)
    elif name=='download':rect(5,1,6,5);fill((2,4),(9,4),(5,8));line((1,8),(1,10),(10,10),(10,8))
    elif name=='filter':rect(1,2,10,3);rect(3,5,8,6);rect(5,8,6,9)
    elif name in ('like','liked'):
        pixels=['..###..###..','.##########.','############','############',
                '.##########.','..########..','...######...','....####....','.....##.....']
        for row,s in enumerate(pixels):
            for col,pixel in enumerate(s):
                if pixel=='#' and (name=='liked' or row in (0,8) or col in (0,11) or
                        any(pixels[r][c]=='.' for r,c in ((row,col-1),(row,col+1),(row-1,col),(row+1,col)))):
                    pen.point((col,row+1),'white')
    elif name=='clock':
        ring(0,0,11,11);line((5,2),(5,6),(8,7));line((6,2),(6,5),(8,6))
    elif name=='delete':
        rect(1,2,10,3);rect(4,0,7,1);rect(2,4,9,10)
        for x0 in (4,7):rect(x0,5,x0,9,'#0000')
    elif name=='locate':
        ring(1,1,10,10);rect(5,4,6,7);rect(4,5,7,6)
        rect(5,0,6,2);rect(5,9,6,11);rect(0,5,2,6);rect(9,5,11,6)
    elif name in ('queue','enqueue'):
        rect(1,1,10,2);rect(1,5,5,6);rect(1,9,5,10)
        if name=='queue':fill((7,4),(7,10),(11,7))
        else:rect(8,5,9,10);rect(6,7,11,8)
    elif name=='more':
        for x0 in (1,5,9):rect(x0,5,x0+1,6)
    sheet.paste(icon,(idx%8*12,idx//8*12))
png(sheet,T/'gui/controls.png')

# The matching walnut cabinets have distinct tools and controls. The binder
# presses a brass seal. The channel machine aligns two violet-centred platters.
def station(kind,phase):
    tune=kind=='channel_station'
    unseal=kind=='unsealer'
    working=phase=='working'
    frames=16 if working else 1
    colors=['#49385b','#8568ba','#c59bee','#f1dcff'] if tune else ['#654026','#ae7134','#e4a247','#ffdd8e']
    if unseal:colors=['#1e403e','#30766b','#58bcab','#beffe4']
    lamp={'empty':'#6d473b','loaded':'#e5a84e','working':colors[3],'ready':'#92edaa'}[phase]
    occupied=phase!='empty'
    front=Image.new('RGB',(16,16*frames))
    deck=Image.new('RGB',front.size)
    for k in range(frames):
        frame=Image.open(T/'block/engraver_front_empty.png').convert('RGB')
        f=ImageDraw.Draw(frame)
        f.rectangle((3,2,12,4),colors[1]); f.line((3,2,12,2),colors[2])
        f.rectangle((4,3,9,4),'#40291e'); f.line((11,3,12,4),lamp,2)
        f.line((4,4,9,4),'#58402f')
        if occupied:f.line((4,3,(4+(k*6//16)) if working else 9,3),lamp)
        f.rectangle((5,7,10,12),'#362422')
        if unseal:
            # Open lock and a horizontal status lamp.
            f.line((7,9,7,8,8,7,9,7,10,8),colors[3])
            f.rectangle((5,9,9,11),colors[1]);f.line((5,9,9,9),colors[2])
            f.point((7,10),'#162425')
            if working:f.point((5+k//4,11),colors[3])
        elif tune:
            for i,h in enumerate([2,4,3,1]):
                if working:h=1+int(3.9*(1+math.sin(k*math.pi/4+i))/2)
                f.line((6+i,11,6+i,12-h),colors[2] if i%2 else colors[1])
            f.point((7,8),colors[3])
        else:
            f.line((6,9,6,8,7,7,8,7,9,8,9,9),colors[3])
            f.rectangle((5,9,10,11),colors[1]);f.line((5,9,10,9),colors[2])
            f.rectangle((7,9,8,10),'#3c2622');f.point((8,11),'#734127')
            if phase=='ready':f.line((7,10,8,10),lamp)
        front.paste(frame,(0,16*k))
        board=Image.new('RGB',(16,16),'#302017')
        d=ImageDraw.Draw(board)
        seed=random.Random(631)
        for y in range(1,15):
            for x in range(1,15):
                col=seed.choice(['#75432c','#8c5032','#72442e','#844b30'])
                if y==1 or x==1:col='#b5744f'
                if y==14 or x==14:col='#663c29'
                d.point((x,y),col)
        for x in [2,13]:
            for y in [2,13]:d.point((x,y),colors[2])
        def disc(cx,cy,r):
            for dy in range(-r,r+1):
                for dx in range(-r,r+1):
                    a=math.hypot(dx,dy)
                    if a>r+.28:continue
                    col='#4c2b21' if dy>0 else colors[1]
                    if a<r-.66:
                        col='#493326' if dy>0 else '#694431'
                        if occupied:
                            angle=math.atan2(dy,dx)-k*math.pi/8
                            col=('#32303b' if int(a)%2 else '#201f26') if math.cos(2*angle)<.78 else '#5c5665'
                            if a<r*.42:col=lamp if phase=='ready' else colors[2]
                    if a==0:col=colors[3] if not occupied else '#372531'
                    d.point((cx+dx,cy+dy),col)
        if unseal:
            disc(7,8,6)
            for x in (2,13):
                d.line((x,3,x,12),'#381f1d');d.line((x,4,x,11),colors[1])
            sweep=4+round((1-math.cos(k*math.pi/8))*3.5) if working else 3
            d.rectangle((2,sweep-1,13,sweep+1),colors[0])
            d.line((3,sweep-1,12,sweep-1),colors[2])
            d.line((4,sweep,11,sweep),colors[3] if working else colors[1])
            d.point((2,sweep),lamp);d.point((13,sweep),lamp)
            if phase=='ready': d.line((6,8,7,9,9,7),colors[3])
        elif tune:
            disc(5,6,4);disc(10,9,4)
            for x,y in [(10,3),(11,3),(12,4),(12,5),(3,10),(3,11),(4,12),(5,12)]:
                d.point((x,y),lamp if occupied else colors[0])
            d.line((6,3,9,3),colors[1]);d.line((6,12,9,12),colors[1])
            if working:d.point((6+k//4,3),colors[3]);d.point((9-k//4,12),colors[3])
        else:
            disc(7,8,6)
            d.rectangle((5,2,10,4),'#35261e');d.rectangle((6,2,9,3),colors[1])
            d.line((6,2,9,2),colors[3])
            press=5+int((1-math.cos(k*math.pi/4))*1.6) if working else 4
            d.rectangle((6,3,8,press),'#a0927d');d.line((6,3,6,press),'#e2d7b6')
            d.rectangle((5,press-1,9,press+1),colors[0]);d.rectangle((5,press-1,9,press),colors[2])
            d.line((6,press-1,8,press-1),colors[3])
        d.line((12,13,13,13),lamp)
        deck.paste(board,(0,k*16))
    for part,strip in [('front',front),('deck',deck)]:
        path=T/f'block/{kind}_{part}_{phase}.png'
        png(strip,path)
        if working:write(Path(str(path)+'.mcmeta'),{'animation':{'frametime':2,'interpolate':False}})
    name=kind+('' if phase=='empty' else '_'+phase)
    template=json.loads((A/'models/block/engraver.json').read_text())
    tex=template['textures']
    for part in ('front','deck'):tex[part]=f'cloudvinyl:block/{kind}_{part}_{phase}'
    tex['rim']='minecraft:block/amethyst_block' if tune else 'minecraft:block/cut_copper'
    if unseal:tex['rim']='minecraft:block/oxidized_cut_copper'
    parts=template['elements'][:5]
    def raised(x,z,x1,z1,h):
        parts.append({'from':[x,15,z],'to':[x1,h,z1],'faces':{s:{'texture':'#deck' if s=='up' else '#rim'} for s in ['north','east','south','west','up']}})
    h=15.8 if occupied else 15.4
    if unseal:
        raised(2,3,3,13,15.9);raised(13,3,14,13,15.9);raised(3,3,13,13,h)
    elif tune:
        raised(2,3,9,9,h); raised(7,9,14,13,h); raised(9,6,14,9,h)
        raised(2,10,6,13,15.55);raised(10,2,14,6,15.55)
    else:
        raised(5,2,11,5,16);raised(3,5,13,12,h);raised(5,12,10,14,h)
    template['elements']=parts
    write(A/f'models/block/{name}.json',template)
for kind in ('binder','channel_station','unsealer'):
    stages=('empty','loaded','working','ready')
    for stage in stages:station(kind,stage)
    write(A/f'blockstates/{kind}.json',{'variants':{
        f'facing={face},phase={phase}':{'model':'cloudvinyl:block/'+kind+('' if phase=='empty' else '_'+phase),'y':90*i}
        for i,face in enumerate(['north','east','south','west']) for phase in stages}})
    write(A/f'items/{kind}.json',{'model':{'type':'minecraft:model','model':'cloudvinyl:block/'+kind}})
    write(S/f'data/cloudvinyl/loot_table/blocks/{kind}.json',{'type':'minecraft:block','pools':[{'rolls':1,'conditions':[{'condition':'minecraft:survives_explosion'}],'entries':[{'type':'minecraft:item','name':'cloudvinyl:'+kind}]}]})
for tag in ['mineable/pickaxe','needs_iron_tool']:
    write(S/f'data/minecraft/tags/block/{tag}.json',{'replace':False,'values':['cloudvinyl:engraver','cloudvinyl:binder','cloudvinyl:channel_station','cloudvinyl:spotlight','cloudvinyl:unsealer']})

# Inlaid plaques, one square per mark. Partition the cabinet sides so the
# pack's wood still supplies every other pixel and no layer can z-fight.
def insignia():
    for name,color,light,pattern in [
        ('lock','#e8a44b','#ffdd81',('  +++  ',' +   + ',' +   + ','#######','### ###','### ###','#######')),
        ('loop','#53c096','#afffe0',('    +  ',' +++++ ','+   + +','+     +','+ #   #',' ##### ','  #    ')),
        ('master','#e8a344','#fff1a1',('   +   ','   +   ','+ +#+ +','+#####+',' ##### ',' +++++ ','       ')),
        ('link','#af87dd','#edd3ff',(' +++   ','+   +  ','+  +#+ ',' + #  #','  +#+ #','   #  #','    ## '))]:
        icon=Image.new('RGB',(16,16),'#321e18')
        draw=ImageDraw.Draw(icon)
        draw.rectangle((1,1,14,14),'#50332a')
        draw.line((1,14,14,14),'#24191a')
        for y,row in enumerate(pattern):
            for x,pixel in enumerate(row):
                if pixel!=' ': draw.rectangle((2*x+1,2*y+1,2*x+2,2*y+2),color if pixel=='#' else light)
        png(icon,T/f'block/mark_{name}.png')
    for mask in [1,3,4,5,7,20,21,23]:
        marks=[name for bit,name in ((1,'lock'),(2,'loop'),(4,'master' if mask&16 else 'link')) if mask&bit]
        for gold in (False,True):
            model=json.loads((A/'models/block/collector_jukebox.json').read_text())
            if gold:
                parts=[v for v in model['elements'] if v['from'][1]!=2 or v['to'][1]!=14]
            else:
                parts=[{'from':[0,0,0],'to':[16,16,16],'faces':{face:{'texture':'#'+tex,'cullface':face} for face,tex in [('up','top'),('down','side')]}}]
                model['textures']={}
            def rect(l,t,r,b,tex='side'):
                if l>=r:return
                for direction in ['north','south','east','west']:
                    u,v=(16-r,16-l) if direction in ['north','east'] else (l,r)
                    along=direction in ('north','south')
                    uv=[l,t,r,b] if tex=='side' else [0,0,16,16]
                    parts.append({'from':[u if along else 0,16-b,0 if along else u],
                        'to':[v if along else 16,16-t,16 if along else v],
                        'faces':{direction:{'texture':'#'+tex,'cullface':direction,'uv':uv}}})
            x=8-len(marks)*2
            rect(0,2 if gold else 0,16,9);rect(0,13,16,14 if gold else 16)
            rect(0,9,x,13)
            for mark in marks:
                model['textures'][mark]='cloudvinyl:block/mark_'+mark
                rect(x,9,x+4,13,mark);x+=4
            rect(x,9,16,13)
            model['elements']=parts
            write(A/f'models/block/marked_{mask+(8 if gold else 0)}.json',model)
insignia()
