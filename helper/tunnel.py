import socket,threading,sys,os
from urllib.parse import urlparse
import json; proxy=urlparse(json.load(open(os.path.expanduser('~/.config/muse-hands/config.json')))['proxy']); ph=proxy.hostname; pp=3128
# tailscale proxy port 3130 per helper
pp=3130
target=sys.argv[1]; tport=int(sys.argv[2]); lport=int(sys.argv[3])
def pipe(a,b):
 try:
  while True:
   d=a.recv(65536)
   if not d: break
   b.sendall(d)
 except: pass
 try:b.shutdown(socket.SHUT_WR)
 except:pass
srv=socket.socket(); srv.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1); srv.bind(('127.0.0.1',lport)); srv.listen(5)
print('listening',lport,flush=True)
while True:
 c,_=srv.accept()
 up=socket.create_connection((ph,pp),timeout=15)
 req=f"CONNECT {target}:{tport} HTTP/1.1\r\nHost: {target}:{tport}\r\n\r\n"
 up.sendall(req.encode()); buf=b''
 while b'\r\n\r\n' not in buf: buf+=up.recv(4096)
 print(buf.split(b'\r\n')[0],flush=True)
 if b' 200 ' not in buf.split(b'\r\n')[0]: c.close(); up.close(); continue
 threading.Thread(target=pipe,args=(c,up),daemon=True).start(); threading.Thread(target=pipe,args=(up,c),daemon=True).start()
