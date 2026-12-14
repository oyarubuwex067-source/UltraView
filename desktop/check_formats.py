"""Run against a local desktop build. Requires Pillow and a sparse-file capable filesystem."""
import os,struct,subprocess,sys,tempfile
from pathlib import Path
from PIL import Image

def bigtiff(file):
    offset=(1<<32)+4096
    with file.open('wb') as out:
        out.write(struct.pack('<2sHHHQQ',b'II',43,8,0,16,10))
        tags=[(256,4,1,256),(257,4,1,192),(258,3,3,0x800080008),(259,3,1,1),
              (262,3,1,2),(273,16,1,offset),(277,3,1,3),(278,4,1,192),
              (279,16,1,256*192*3),(284,3,1,1)]
        for entry in tags:out.write(struct.pack('<HHQQ',*entry))
        out.write(bytes(8))
        out.seek(offset)
        out.write(bytes([33,123,214])*256*192)

with tempfile.TemporaryDirectory() as tmp:
    folder=Path(tmp)
    env=dict(os.environ,XDG_CACHE_HOME=tmp)
    def run(f):
        return subprocess.check_output([sys.argv[1],"--prepare",str(f)],env=env,text=True).splitlines()[-1]
    for ext in ['jpg','png','tiff','btf']:
        f=folder/('星空 样本.'+ext)
        if ext=='btf':bigtiff(f)
        else:Image.new('RGB',(1599,1149),(33,123,214)).save(f)
        result=run(f)
        assert result.startswith('READY ') and run(f)==result.replace('READY','HIT')
        root=next(folder.rglob('image_files'))
        level=max(int(x.name) for x in root.iterdir() if x.name.isdigit())
        with Image.open(root/str(level)/'0_0.png') as tile:
            assert all(abs(a-b)<3 for a,b in zip(tile.getpixel((14,22)),(33,123,214)))
        print(ext,f.stat().st_size,'passed')
        f.write_bytes(b'bad file')
        assert subprocess.run([sys.argv[1],'--prepare',str(f)],env=env,stdout=subprocess.PIPE).returncode!=0
        import shutil
        shutil.rmtree(root.parent)
