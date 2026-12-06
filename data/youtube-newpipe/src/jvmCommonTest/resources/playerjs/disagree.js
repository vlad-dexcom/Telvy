var _yt_player={};(function(g){var window=this;
// Synthetic player for Telvy's extractor tests (signed-in-streams §3.4 item 1, AC-14…AC-17).
// Written from scratch for Telvy; it mirrors only the *structure* the preprocessor looks for and contains no code
// from YouTube's player, yt-dlp or SmartTube. Licensed with the repository (GPL-3.0).
// Two candidates that disagree for n starting with Z.
var tbl=["q","r","s","t"];
var inherit=function(a,b){a.prototype=Object.create(b.prototype);a.prototype.constructor=a};
function Base(){}
Base.prototype.noop=function(){};
var U=function(a,b){this.base=a;this.strict=b;this.q={}};
inherit(U,Base);
U.prototype.set=function(a,b){this.q[a]=b};
U.prototype.get=function(a){return this.q[a]};
U.prototype.finish=function(){var n=this.q.n;if(n!==undefined)this.q.n=nT(n);var s=this.q.s;if(s)this.q.s=encodeURIComponent(sT(decodeURIComponent(s)))};
function nT(a){var b=a.split("");b.reverse();var c=b.shift();b.push(c);return b.join("")+tbl[a.length%4]}
function sT(a){var b=a.split("");b.splice(0,2);b.reverse();var c=b[0];b[0]=b[5%b.length];b[5%b.length]=c;return b.join("")}
var re=/[;}{(]+\/;/g, half=tbl.length/2/1, str="};{(", tpl=`a${"}"}b{`;
/* a comment with } ; { and ( */
// another one with } ; {
g.boom=function(){throw new Error("side effect ran")};
g.boom();
function trap(){}(0,g.boom)();
(function(){throw new Error("iife ran")})();
document.body.appendChild(null);
g.Sv=function(a,b,c){var d=new U(a,!0);c&&d.set(b,c);d.set("alr","yes");return d};
var V=function(a,b){U.call(this,a,b)};
inherit(V,U);
V.prototype.finish=function(){var n=this.q.n;if(n!==undefined)this.q.n=n.charAt(0)=="Z"?"other":nT(n);var s=this.q.s;if(s)this.q.s=encodeURIComponent(sT(decodeURIComponent(s)))};
g.Sw=function(a,b,c){var d=new V(a,!0);c&&d.set(b,c);d.set("alr","yes");return d};

g.cfg={signatureTimestamp:20788,other:1};
})(_yt_player);
