package com.prashantroy.musehands;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;
/** Strict JSON parser for the small command envelope: duplicate keys and trailing data rejected. */
public final class StrictJson {
    private final String s; private int i;
    private StrictJson(String s){this.s=s;}
    public static Object parse(byte[] raw) throws Exception{
        // Reject invalid UTF-8 instead of silently substituting U+FFFD.
        String text=StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(raw)).toString();
        StrictJson p=new StrictJson(text); p.ws(); Object v=p.value(0); p.ws();
        if(p.i!=p.s.length()) throw new Exception("trailing data");
        return v;
    }
    private void ws(){while(i<s.length()&&" \t\r\n".indexOf(s.charAt(i))>=0)i++;}
    private char peek()throws Exception{if(i>=s.length())throw new Exception("eof");return s.charAt(i);}
    private void expect(char c)throws Exception{ws();if(peek()!=c)throw new Exception("expected "+c);i++;}
    private Object value(int depth)throws Exception{
        if(depth>8)throw new Exception("nesting too deep");
        ws(); char c=peek();
        if(c=='{')return object(depth); if(c=='[')return array(depth); if(c=='"')return string();
        if(s.startsWith("true",i)){i+=4;return Boolean.TRUE;}
        if(s.startsWith("false",i)){i+=5;return Boolean.FALSE;}
        if(s.startsWith("null",i)){i+=4;return null;}
        return number();
    }
    private Map<String,Object> object(int depth)throws Exception{
        expect('{'); Map<String,Object> m=new LinkedHashMap<>(); ws();
        if(peek()=='}'){i++;return m;}
        while(true){
            ws(); String k=string();
            if(m.containsKey(k))throw new Exception("duplicate key "+k);
            expect(':'); m.put(k,value(depth+1)); ws();
            char c=peek(); i++;
            if(c=='}')return m; if(c!=',')throw new Exception("expected comma");
        }
    }
    private List<Object> array(int depth)throws Exception{
        expect('['); List<Object> a=new ArrayList<>(); ws();
        if(peek()==']'){i++;return a;}
        while(true){a.add(value(depth+1));ws();char c=peek();i++;if(c==']')return a;if(c!=',')throw new Exception("expected comma");}
    }
    private String string()throws Exception{
        expect('"'); StringBuilder b=new StringBuilder();
        while(i<s.length()){
            char c=s.charAt(i++);
            if(c=='"')return b.toString();
            if(c<0x20)throw new Exception("control in string");
            if(c!='\\'){b.append(c);continue;}
            if(i>=s.length())break; char e=s.charAt(i++);
            switch(e){
                case '"':b.append('"');break; case '\\':b.append('\\');break; case '/':b.append('/');break;
                case 'b':b.append('\b');break; case 'f':b.append('\f');break; case 'n':b.append('\n');break;
                case 'r':b.append('\r');break; case 't':b.append('\t');break;
                case 'u':
                    if(i+4>s.length())throw new Exception("bad unicode");
                    String hex=s.substring(i,i+4);
                    for(int j=0;j<4;j++){
                        char h=hex.charAt(j);
                        boolean hexDigit=(h>='0'&&h<='9')||(h>='a'&&h<='f')||(h>='A'&&h<='F');
                        if(!hexDigit)throw new Exception("bad unicode");
                    }
                    char decoded=(char)Integer.parseInt(hex,16);
                    if(decoded<0x20||Character.isSurrogate(decoded))throw new Exception("bad unicode");
                    b.append(decoded); i+=4; break;
                default:throw new Exception("bad escape");
            }
        }
        throw new Exception("unterminated string");
    }
    private Number number()throws Exception{
        int start=i;
        if(peek()=='-')i++;
        while(i<s.length()&&"0123456789.eE+-".indexOf(s.charAt(i))>=0)i++;
        if(start==i)throw new Exception("bad value");
        String n=s.substring(start,i);
        try{return Long.parseLong(n);}catch(Exception e){return Double.parseDouble(n);}
    }
}
