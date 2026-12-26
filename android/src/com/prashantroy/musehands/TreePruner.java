package com.prashantroy.musehands;

import java.util.*;

/**
 * Pure pruning/pagination logic for observed trees, separated from
 * Android AccessibilityNodeInfo so it is unit-testable on the JVM.
 * The accessibility service converts nodes to NodeData; this class
 * decides what is worth returning, dedupes, redacts and pages.
 */
public final class TreePruner {
    private TreePruner(){}

    public static final int MAX_TEXT=240;
    public static final int DEFAULT_LIMIT=200;
    public static final int MAX_LIMIT=300;
    public static final int MAX_OFFSET=10000;

    public static final class NodeData {
        public String className="",text="",contentDescription="",hint="",
            stateDescription="",viewId="",paneTitle="",tooltip="";
        public int left,top,right,bottom;
        public int windowIndex;
        public boolean visible=true,clickable,longClickable,enabled=true,
            checked,selected,focused,scrollable,password,editable;
        public boolean boundsFallback;
        public NodeData(){}
        public NodeData(String className,String text,int l,int t,int r,int b){
            this.className=className;this.text=text;
            left=l;top=t;right=r;bottom=b;
        }
    }

    public static final class Element {
        public int index; // global 0-based index in pruned list
        public int sourceIndex; // index into collected NodeData/node refs
        public String role,className,text,contentDescription,hint,
            stateDescription,viewId,paneTitle,tooltip;
        public int[] bounds;
        public int windowIndex;
        public boolean clickable,longClickable,enabled,checked,selected,
            focused,scrollable,password,editable,redacted,boundsFallback;
        public List<String> redactionReasons=new ArrayList<>();
    }

    /** Safe counts only: no text, package names or identifiers. */
    public static final class Diagnostics {
        public int rawNodes,keptNodes,invisibleNodes,emptyBoundsNodes,
            noSignalNodes,duplicateNodes,textNodes,clickableNodes,
            editableNodes,webViewNodes,composeLikeNodes,viewIdNodes;
        public boolean fallbackUsed;
    }

    public static final class Result {
        public List<Element> elements;
        public Diagnostics diagnostics;
    }

    public static final class Page {
        public List<Element> elements;
        public int total,offset,limit;
        public boolean truncated;
        public Integer nextOffset;
    }

    public static String roleFor(String className,boolean scrollable,
                                 boolean editable,boolean clickable){
        String c=className==null?"":className;
        String simple=c.substring(c.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
        if(editable||simple.contains("edittext")) return "textfield";
        if(simple.contains("checkbox")) return "checkbox";
        if(simple.contains("radiobutton")) return "radio";
        if(simple.contains("switch")||simple.contains("toggle")) return "switch";
        if(simple.contains("button")) return "button";
        if(simple.contains("image")) return "image";
        if(simple.contains("webview")) return "webview";
        if(simple.contains("recyclerview")||simple.contains("listview")
            ||simple.contains("scrollview")) return "list";
        if(simple.contains("textview")) return "text";
        if(scrollable) return "scrollable";
        if(clickable) return "clickable";
        return simple.isEmpty()?"node":simple;
    }

    private static String clean(String s){
        if(s==null) return "";
        String t=s.replaceAll("\\s+"," ").trim();
        if(t.length()>MAX_TEXT) t=t.substring(0,MAX_TEXT-1)+"…";
        return t;
    }

    private static boolean hasSignal(NodeData n){
        return !clean(n.text).isEmpty()||!clean(n.contentDescription).isEmpty()
            ||!clean(n.hint).isEmpty()||!clean(n.stateDescription).isEmpty()
            ||!clean(n.paneTitle).isEmpty()||!clean(n.tooltip).isEmpty()
            ||!clean(n.viewId).isEmpty()
            ||n.clickable||n.longClickable||n.editable||n.scrollable
            ||n.focused||n.checked||n.selected||n.password;
    }

    private static boolean worthKeeping(NodeData n){
        if(!n.visible) return false;
        if(n.right<=n.left||n.bottom<=n.top) return false;
        return hasSignal(n);
    }

    private static Element toElement(NodeData n,int sourceIndex,int index){
        Element e=new Element();
        e.index=index; e.sourceIndex=sourceIndex;
        e.className=n.className==null?"":n.className;
        e.role=roleFor(e.className,n.scrollable,n.editable,n.clickable);
        e.bounds=new int[]{n.left,n.top,n.right,n.bottom};
        e.windowIndex=n.windowIndex;
        e.boundsFallback=n.boundsFallback;
        e.clickable=n.clickable; e.longClickable=n.longClickable;
        e.enabled=n.enabled; e.checked=n.checked;
        e.selected=n.selected; e.focused=n.focused;
        e.scrollable=n.scrollable; e.password=n.password;
        e.editable=n.editable;
        e.viewId=clean(n.viewId);
        e.paneTitle=clean(n.paneTitle);
        e.tooltip=clean(n.tooltip);
        Set<String> reasons=new LinkedHashSet<>();
        e.text=redactField(n.text,n.password,reasons);
        e.contentDescription=redactField(n.contentDescription,n.password,reasons);
        e.hint=redactField(n.hint,n.password,reasons);
        e.stateDescription=redactField(n.stateDescription,n.password,reasons);
        e.paneTitle=redactField(e.paneTitle,n.password,reasons);
        e.tooltip=redactField(e.tooltip,n.password,reasons);
        e.redactionReasons=new ArrayList<>(reasons);
        e.redacted=!reasons.isEmpty();
        return e;
    }

    /** Prune, dedupe and redact. Order preserved (depth-first reading order). */
    public static List<Element> prune(List<NodeData> nodes){
        return pruneWithDiagnostics(nodes).elements;
    }

    /**
     * Prune with diagnostics. If pruning would return nothing despite raw
     * nodes existing (Tesco returned 0 elements on S22: a Compose/WebView
     * hierarchy whose nodes carry no text/clickable signal, or are marked
     * not visible to the user), fall back to structural nodes so observe
     * is never silently empty and Muse can still scroll/swipe/tap a
     * container. Fallback prefers visible bounded nodes, then any node.
     */
    public static Result pruneWithDiagnostics(List<NodeData> nodes){
        Result result=new Result();
        Diagnostics d=new Diagnostics();
        result.diagnostics=d;
        List<Element> out=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        d.rawNodes=nodes.size();
        for(int ni=0;ni<nodes.size();ni++){
            NodeData n=nodes.get(ni);
            String cls=n.className==null?"":n.className;
            if(!n.visible) d.invisibleNodes++;
            if(n.right<=n.left||n.bottom<=n.top) d.emptyBoundsNodes++;
            if(!hasSignal(n)) d.noSignalNodes++;
            if(!clean(n.text).isEmpty()
                ||!clean(n.contentDescription).isEmpty()) d.textNodes++;
            if(n.clickable||n.longClickable) d.clickableNodes++;
            if(n.editable) d.editableNodes++;
            if(cls.toLowerCase(Locale.ROOT).contains("webview"))
                d.webViewNodes++;
            if(cls.contains("Compose")||cls.contains("AndroidComposeView"))
                d.composeLikeNodes++;
            if(!clean(n.viewId).isEmpty()) d.viewIdNodes++;
            if(!worthKeeping(n)) continue;
            String key=clean(n.text)+"|"+clean(n.contentDescription)+"|"
                +clean(n.viewId)+"|"+n.left+","+n.top+","+n.right+","+n.bottom
                +"|"+n.className+"|w"+n.windowIndex;
            if(!seen.add(key)){ d.duplicateNodes++; continue; }
            out.add(toElement(n,ni,out.size()));
        }
        if(out.isEmpty()&&!nodes.isEmpty()){
            d.fallbackUsed=true;
            Set<String> fallbackSeen=new HashSet<>();
            // Pass 1 visible bounded, pass 2 any raw node.
            for(int pass=0;pass<2&&out.isEmpty();pass++){
                for(int ni=0;ni<nodes.size()&&out.size()<100;ni++){
                    NodeData n=nodes.get(ni);
                    if(pass==0&&(!n.visible||n.right<=n.left
                        ||n.bottom<=n.top)) continue;
                    String key=n.className+"|"+n.left+","+n.top+","
                        +n.right+","+n.bottom+"|w"+n.windowIndex;
                    if(!fallbackSeen.add(key)) continue;
                    out.add(toElement(n,ni,out.size()));
                }
            }
        }
        d.keptNodes=out.size();
        result.elements=out;
        return result;
    }

    private static String redactField(String raw,boolean password,
                                      Set<String> reasons){
        Redactor.Result r=Redactor.redact(clean(raw),password);
        reasons.addAll(r.reasons);
        return r.text;
    }

    public static Page page(List<Element> all,int offset,int limit){
        int off=Math.max(0,Math.min(offset,MAX_OFFSET));
        int lim=Math.max(1,Math.min(limit,MAX_LIMIT));
        Page p=new Page();
        p.total=all.size(); p.offset=off; p.limit=lim;
        if(off>=all.size()){
            p.elements=new ArrayList<>();
            p.truncated=false; p.nextOffset=null;
            return p;
        }
        int end=Math.min(all.size(),off+lim);
        p.elements=new ArrayList<>(all.subList(off,end));
        p.truncated=end<all.size();
        p.nextOffset=p.truncated?end:null;
        return p;
    }
}
