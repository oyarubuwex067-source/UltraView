const { chromium } = require(process.env.PLAYWRIGHT_MODULE || 'playwright');
const http=require('node:http');
const fs=require('node:fs');
const path=require('node:path');
const assert=require('node:assert/strict');
const {execFileSync}=require('node:child_process');
const assets=path.resolve(__dirname,'../../renderer/src/main/assets/deepzoom');
const fixture=path.resolve(process.argv[2]);
const outputs=path.resolve(process.argv[3]);
const comparison = process.env.BASELINE_VIEWER;
const full = process.env.SEAMS_FULL === '1';
const variants=(comparison?['old-never','old-always','old-at-rest','old-webgl','old-noblend']:[]).concat(process.env.EXCLUDE_CURRENT ? [] : 'current');
const server=http.createServer((req,res)=>{
  const url=new URL(req.url,'http://127.0.0.1');
  const name=decodeURIComponent(url.pathname).slice(1);
  if(!/^[a-zA-Z0-9_./-]+$/.test(name)||name.includes('..')) return res.writeHead(400).end();
  const root=/^(opaque|alpha|stripes)\//.test(name)?fixture:assets;
  const file=path.join(root,name);
  if(!fs.existsSync(file)||!fs.statSync(file).isFile()) return res.writeHead(404).end();
  const mime={'.html':'text/html;charset=utf-8','.js':'text/javascript','.css':'text/css','.dzi':'application/xml','.png':'image/png'};
  res.writeHead(200,{'Content-Type':mime[path.extname(file)]||'text/plain'});
  if(name==='viewer.js'){
    return res.end(fs.readFileSync(file));
  }
  fs.createReadStream(file).pipe(res);
});
(async()=>{
 await new Promise(r=>server.listen(0,'127.0.0.1',r));
 const url='http://127.0.0.1:'+server.address().port;
 let browser;
 try{
   browser=await chromium.launch({headless:true, executablePath:process.env.CHROME, args:['--enable-unsafe-swiftshader','--use-angle=swiftshader']});
   const results=[];
   for (const variant of variants) {
    for(const kind of ['opaque','alpha','stripes']){
     for(const dpr of (variant==='current'?(full?[1,1.25,2,3]:[1.25,2]):[1.25,2])){
      const page=await browser.newPage({viewport:{width:551,height:409},deviceScaleFactor:dpr});
      const errors=[];
      page.on('pageerror',e=>errors.push(String(e)));
      await page.route('**/viewer.js',async route=>{
        const isOld=variant.startsWith('old-');
        let s=fs.readFileSync(isOld?comparison:path.join(assets,'viewer.js'),'utf8');
        s=s.replace("viewer.addHandler('open',","window.__testViewer = viewer; viewer.addHandler('open',");
        if(variant==='old-always') s=s.replace("drawer: 'canvas',","drawer:'canvas', subPixelRoundingForTransparency: OpenSeadragon.SUBPIXEL_ROUNDING_OCCURRENCES.ALWAYS,");
        if(variant==='old-at-rest') s=s.replace("drawer: 'canvas',","drawer:'canvas', subPixelRoundingForTransparency: OpenSeadragon.SUBPIXEL_ROUNDING_OCCURRENCES.ONLY_AT_REST,");
        if(variant==='old-webgl') {
          s=s.replace("drawer: 'canvas',","drawer:['webgl','canvas'],");
          s=s.replace("'tile-drawn'", "'tile-loaded'");
        }
        if(variant==='old-noblend') s=s.replace('blendTime: 0.08','blendTime: 0');
        await route.fulfill({body:s,contentType:'text/javascript'});
      });
      await page.goto(url+'/index.html?dzi=/'+kind+'/image.dzi');
      await page.waitForFunction(()=>window.UltraView?.status().firstTile,null,{timeout:10000});
      const actual = await page.evaluate(()=>__testViewer.drawer.getType());
      for(const rotation of (variant==='current'?(full?[0,90,180,270]:[0,90]):[0,90])){
       for(const physicalZoom of (kind==='stripes'?[1,1.217]:[1.217,.773])){
        await page.evaluate(({rotation,physicalZoom})=>{
          const v=__testViewer,i=v.world.getItemAt(0),p=OpenSeadragon.Point;
          if(typeof UltraView.restoreViewState==='function') UltraView.restoreViewState({x:800.237,y:576.473,zoom:physicalZoom,rotation});
          else {
            v.viewport.setRotation(rotation,true);
            v.viewport.panTo(i.imageToViewportCoordinates(new p(800.237,576.473)),true);
            v.viewport.zoomTo(i.imageToViewportZoom(physicalZoom/devicePixelRatio),null,true);
            v.viewport.applyConstraints(true);
          }
        }, {rotation,physicalZoom});
        await page.waitForFunction(()=>__testViewer.world.getItemAt(0).getFullyLoaded(),null,{timeout:10000});
        // A screenshot, not just canvas readback, captures final compositor artifacts.
        await page.waitForTimeout(125);
        const stem=variant+'_'+kind+'_'+dpr+'_'+rotation+'_'+physicalZoom;
        const output=path.join(outputs,stem+'.png');
        await page.screenshot({path:output,scale:'device'});
        const values=JSON.parse(execFileSync('python3',[path.join(__dirname,'measure.py'),output,kind],{encoding:'utf8'}));
        results.push({variant,kind,dpr,rotation,physicalZoom,actual,...values});
        if(variant==='current') {
          assert.equal(values.dark,0,stem);
          assert.equal(values.alphaDeviation,0,stem);
          assert.equal(values.opaqueDeviation,0,stem);
          if(kind==='stripes' && physicalZoom===1) assert.equal(values.nonSource,0,stem);
          if(kind==='opaque' && physicalZoom===1.217){
            const initial=await page.evaluate(()=>UltraView.viewState());
            assert.equal(initial.rotation,rotation);
            assert(Math.abs(initial.x-800.237)<0.02 && Math.abs(initial.y-576.473)<0.02);
            assert(Math.abs(initial.zoom-physicalZoom)<1e-5);
            assert.equal(await page.evaluate(()=>UltraView.restoreViewState({x:1,y:2,zoom:-1,rotation:0})),false);
            const recrop=await page.evaluate(()=>{
              UltraView.beginCrop();
              const a = UltraView.commitCrop();
              UltraView.beginCrop();
              UltraView.rotate(90);
              const b = UltraView.commitCrop();
              UltraView.restoreViewState({x:800.237,y:576.473,zoom:1.217,rotation:__testViewer.viewport.getRotation(true)-90});
              return {a,b,diagnostics:UltraView.diagnostics()};
            });
            assert.deepEqual(recrop.a,recrop.b,'rotate while crop should preserve exact source rectangle');
            assert.equal(recrop.diagnostics.renderer,'canvas');
            assert(recrop.diagnostics.firstTileMs >= recrop.diagnostics.metadataMs);
            assert(recrop.diagnostics.cachedTileCount > 0);
            const beforeHandle=await page.evaluate(()=>{
              UltraView.beginCrop();
              const box=document.getElementById('crop-box').getBoundingClientRect();
              const i=__testViewer.world.getItemAt(0);
              const p=i.viewerElementToImageCoordinates(new OpenSeadragon.Point(box.left,box.top));
              const q=i.viewerElementToImageCoordinates(new OpenSeadragon.Point(box.right,box.bottom));
              return {left:box.left, top:box.top,sx:p.x,sy:p.y,ex:q.x,ey:q.y};
            });
            const previous=await page.evaluate(()=>UltraView.commitCrop());
            await page.evaluate(()=>UltraView.beginCrop());
            await page.mouse.move(beforeHandle.left+1,beforeHandle.top+1);
            await page.mouse.down();
            await page.mouse.move(beforeHandle.left+27,beforeHandle.top+29,{steps:8});
            await page.mouse.up();
            const changed=await page.evaluate(()=>UltraView.commitCrop());
            assert(changed.width<previous.width && changed.height<previous.height,JSON.stringify({changed,previous,rotation}));
            assert(changed.x>=0&& changed.y>=0 && changed.x+changed.width<=1600&&changed.y+changed.height<=1150);
            const previousView=await page.evaluate(()=>UltraView.viewState());
            await page.mouse.move(300,200);
            await page.mouse.down();
            await page.mouse.move(331,227,{steps:7});
            await page.mouse.up();
            await page.waitForTimeout(300);
            const nextView=await page.evaluate(()=>UltraView.viewState());
            assert(Math.hypot(nextView.x-previousView.x,nextView.y-previousView.y)>12);
            await page.waitForFunction(()=>__testViewer.world.getItemAt(0).getFullyLoaded(),null,{timeout:10000});
            const moved=path.join(outputs,stem+'-drag.png');
            await page.screenshot({path:moved,scale:'device'});
            const m=JSON.parse(execFileSync('python3',[path.join(__dirname,'measure.py'),moved,kind],{encoding:'utf8'}));
            assert.equal(m.opaqueDeviation,0,stem+' drag');
          }
        }
       }
      }
      assert.deepEqual(errors,[]);
      await page.close();
     }
    }
   }
   if(!process.env.EXCLUDE_CURRENT){
     // Mixed even/odd backing dimensions can put the 90° pivot between device pixels.
     for(const kind of ['opaque','alpha','stripes']){
       const page=await browser.newPage({viewport:{width:409,height:551}});
       await page.goto(url+'/index.html?dzi=/'+kind+'/image.dzi');
       await page.waitForFunction(()=>window.UltraView?.status().firstTile,null,{timeout:10000});
       for(const rotation of [0,90,270]){
         await page.evaluate(rotation=>UltraView.restoreViewState({x:800,y:575,zoom:1,rotation}),rotation);
         for(const [width,height] of [[551,409],[551,470],[552,471],[409,552]]){
           await page.setViewportSize({width,height});
           await page.waitForFunction(([w,h])=>{
             const v=OpenSeadragon.getViewer(document.getElementById('viewer'));
             return v.drawer.canvas.width===w && v.drawer.canvas.height===h &&
               v.world.getItemAt(0).getFullyLoaded();
           },[width,height],{timeout:5000});
           await page.evaluate(()=>UltraView.actualSize());
           await page.waitForTimeout(120);
           const stem='resize_'+kind+'_'+rotation+'_'+width+'x'+height;
           const file=path.join(outputs,stem+'.png');
           await page.screenshot({path:file,scale:'device'});
           const m=JSON.parse(execFileSync('python3',[path.join(__dirname,'measure.py'),file,kind],{encoding:'utf8'}));
           assert.equal(m.opaqueDeviation,0,stem);
           assert.equal(m.alphaDeviation,0,stem);
           assert.equal(m.dark,0,stem);
           if(kind==='stripes') assert.equal(m.nonSource,0,stem);
         }
       }
       await page.close();
     }
     console.log('PASS: 36 fullscreen resize screenshots');
   }
   if(!process.env.EXCLUDE_CURRENT){
    const page=await browser.newPage({viewport:{width:421,height:333}});
    const levels=[];
    const origin='https://appassets.androidplatform.net';
    await page.route(origin+'/**', async route=>{
      const u=new URL(route.request().url());
      const name=u.pathname.slice(1);
      const tile=/^opaque\/image_files\/(\d+)\//.exec(name);
      if(tile) levels.push(Number(tile[1]));
      const root=name.startsWith('opaque/')?fixture:assets;
      const file=path.join(root,name);
      if(!fs.existsSync(file)||!fs.statSync(file).isFile()) return route.fulfill({status:404,body:''});
      const mime={'.html':'text/html;charset=utf-8','.js':'text/javascript','.css':'text/css','.dzi':'application/xml','.png':'image/png'};
      return route.fulfill({path:file,contentType:mime[path.extname(file)]});
    });
    await page.goto(origin+'/index.html?dzi=/opaque/image.dzi&minlevel=8');
    await page.waitForFunction(()=>window.UltraView?.status().firstTile,null,{timeout:10000});
    assert(levels.length>0 && levels.every(level=>level>=8),levels.join(','));
    assert.equal(await page.evaluate(()=>OpenSeadragon.getViewer(document.getElementById('viewer')).world.getItemAt(0).source.minLevel),8);
    const saved={x:830,y:530,zoom:1.5,rotation:90};
    await page.goto(origin+'/index.html?dzi=/opaque/image.dzi&view='+encodeURIComponent(JSON.stringify(saved)));
    await page.waitForFunction(()=>window.UltraView?.status().firstTile,null,{timeout:10000});
    const initial=await page.evaluate(()=>UltraView.viewState());
    for(const key of Object.keys(saved))assert(Math.abs(initial[key]-saved[key])<0.02,key);
    await page.goto(origin+'/index.html?dzi=/opaque/image.dzi&view=invalid');
    await page.waitForFunction(()=>window.UltraView?.status().firstTile,null,{timeout:10000});
    assert.equal(await page.evaluate(()=>UltraView.viewState().rotation),0);
    await page.close();
   }
   fs.writeFileSync(path.join(outputs,'report.json'),JSON.stringify(results,null,2));
   for(const variant of variants){
    const selected=results.filter(x=>x.variant===variant);
    const maximum=k=>Math.max(0,...selected.map(x=>x[k]||0));
    console.log(variant,[...new Set(selected.map(x=>x.actual))].join('/'),selected.length,'screenshots; dark max',maximum('dark'),'alpha deviation max',maximum('alphaDeviation'),'opaque deviation max',maximum('opaqueDeviation'));
   }
 } finally {if(browser) await browser.close();server.close();}
})().catch(e=>{console.error(e);process.exit(1)});
