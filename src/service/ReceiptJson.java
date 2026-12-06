package service;

import java.util.*;

/** 영수증 응답 전용 JSON reader. 중복 키·잘못된 타입·후행 데이터는 거부합니다. */
final class ReceiptJson {
    private final String input; private int pos;
    ReceiptJson(String input){this.input=input;}
    Object parse(){Object value=value(0);space();if(pos!=input.length())throw invalid();return value;}
    private Object value(int depth){
        if(depth>16)throw invalid();space();if(pos>=input.length())throw invalid();
        char c=input.charAt(pos);
        if(c=='"')return string();
        if(c=='{'){
            pos++;Map<String,Object> map=new LinkedHashMap<>();
            if(!take('}')){do{String key=string();expect(':');if(map.containsKey(key))throw invalid();map.put(key,value(depth+1));}while(take(','));expect('}');}
            return map;
        }
        if(c=='['){pos++;List<Object> rows=new ArrayList<>();if(!take(']')){do{rows.add(value(depth+1));}while(take(','));expect(']');}return rows;}
        if(input.startsWith("null",pos)){pos+=4;return null;}
        int start=pos;if(c=='-')pos++;
        if(pos>=input.length()||!digit(input.charAt(pos)))throw invalid();
        if(input.charAt(pos)=='0')pos++;else while(pos<input.length()&&digit(input.charAt(pos)))pos++;
        try{return Long.valueOf(input.substring(start,pos));}catch(NumberFormatException e){throw invalid();}
    }
    private String string(){
        expect('"');StringBuilder result=new StringBuilder();
        while(pos<input.length()){
            char c=input.charAt(pos++);if(c=='"')return result.toString();
            if(c=='\\'){
                if(pos>=input.length())throw invalid();c=input.charAt(pos++);
                switch(c){
                    case '"':case '\\':case '/':result.append(c);break;
                    case 'b':result.append('\b');break;case 'f':result.append('\f');break;
                    case 'n':result.append('\n');break;case 'r':result.append('\r');break;case 't':result.append('\t');break;
                    case 'u':
                        int code=0;for(int i=0;i<4;i++){if(pos>=input.length())throw invalid();int d=Character.digit(input.charAt(pos++),16);if(d<0)throw invalid();code=code*16+d;}
                        result.append((char)code);break;
                    default:throw invalid();
                }
            }else{if(c<32)throw invalid();result.append(c);}
        }throw invalid();
    }
    private boolean digit(char c){return c>='0'&&c<='9';}
    private void space(){while(pos<input.length()&&" \n\r\t".indexOf(input.charAt(pos))>=0)pos++;}
    private boolean take(char c){space();if(pos<input.length()&&input.charAt(pos)==c){pos++;return true;}return false;}
    private void expect(char c){if(!take(c))throw invalid();}
    private IllegalArgumentException invalid(){return new IllegalArgumentException("영수증 JSON 형식이 올바르지 않습니다. 위치: "+pos);}
}
