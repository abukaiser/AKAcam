package com.abukaiser.akacam;

import java.io.*;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Comparator;

/** Bounded-memory baseline 4:2:0 JPEG writer; reads at most sixteen RGB rows per MCU band. */
public final class SrJpeg {
    public interface Rows { void read(int y, int count, int[] rgb) throws IOException; }
    private static final int[] ZIG={0,1,8,16,9,2,3,10,17,24,32,25,18,11,4,5,12,19,26,33,40,48,41,34,27,20,13,6,7,14,21,28,35,42,49,56,57,50,43,36,29,22,15,23,30,37,44,51,58,59,52,45,38,31,39,46,53,60,61,54,47,55,62,63};
    private static final int[] LQ={16,11,10,16,24,40,51,61,12,12,14,19,26,58,60,55,14,13,16,24,40,57,69,56,14,17,22,29,51,87,80,62,18,22,37,56,68,109,103,77,24,35,55,64,81,104,113,92,49,64,78,87,103,121,120,101,72,92,95,98,112,100,103,99};
    private static final int[] CQ={17,18,24,47,99,99,99,99,18,21,26,66,99,99,99,99,24,26,56,99,99,99,99,99,47,66,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99,99};
    private static final float[][] BASIS=new float[8][4];
    static { for(int k=0;k<8;k++) for(int x=0;x<4;x++) BASIS[k][x]=(float)(.5*(k==0?1/Math.sqrt(2):1)*Math.cos((2*x+1)*k*Math.PI/16)); }

    private final OutputStream out;
    private final int[] qY,qC;
    private final Huff dc,ac;
    private final float[] tmp=new float[64];
    private final int[] coeff=new int[64];
    private final int[] last={0,0,0};
    private final float[][] blocks=new float[6][64];
    private int bitBuffer=0, bitCount=0;

    private static final class Huff {
        final int[] counts, values, code=new int[256], length=new int[256];
        Huff(int[] counts,int[] values) {
            this.counts=counts;this.values=values;
            int n=0,c=0;
            for(int l=1;l<=16;l++){
                for(int j=0;j<counts[l-1];j++){int s=values[n++];code[s]=c++;length[s]=l;}
                c<<=1;
            }
            if(n!=values.length) throw new IllegalArgumentException("Huffman count");
        }
    }
    private SrJpeg(OutputStream output,int quality){
        out=new BufferedOutputStream(output,128*1024);
        int q=Math.max(1,Math.min(100,quality)), scale=q<50?5000/q:200-2*q;
        qY=quant(LQ,scale);qC=quant(CQ,scale);
        dc=new Huff(new int[]{0,1,2,4,5,0,0,0,0,0,0,0,0,0,0,0},new int[]{0,1,2,3,4,5,6,7,8,9,10,11});
        ArrayList<Integer> symbols=new ArrayList<>();symbols.add(0);symbols.add(240);
        for(int run=0;run<16;run++)for(int size=1;size<=10;size++)symbols.add((run<<4)|size);
        symbols.sort(Comparator.comparingInt(SrJpeg::symbolRank));
        int[] values=new int[symbols.size()];for(int i=0;i<values.length;i++) values[i]=symbols.get(i);
        ac=new Huff(new int[]{0,1,1,2,4,5,8,12,20,109,0,0,0,0,0,0},values);
    }
    private static int symbolRank(int s){
        if(s==0)return -100;
        if(s==240)return 26;
        return (s&15)*4+(s>>4)*3;
    }
    private static int[] quant(int[] base,int scale) {int[] a=new int[64];for(int i=0;i<64;i++)a[i]=Math.max(1,Math.min(255,(base[i]*scale+50)/100));return a;}
    private void b(int v)throws IOException{out.write(v&255);}
    private void u16(int v)throws IOException{b(v>>8);b(v);}
    private void marker(int v)throws IOException{b(255);b(v);}
    private void segment(int m,byte[] data)throws IOException{marker(m);u16(data.length+2);out.write(data);}
    private void dqt(int id,int[] q)throws IOException{marker(0xdb);u16(67);b(id);for(int i:ZIG)b(q[i]);}
    private void dht(int id,Huff h)throws IOException{marker(0xc4);u16(19+h.values.length);b(id);for(int v:h.counts)b(v);for(int v:h.values)b(v);}
    private void headers(int w,int h,int orientation)throws IOException{
        marker(0xd8);
        segment(0xe0,new byte[]{'J','F','I','F',0,1,1,0,0,1,0,1,0,0});
        // Minimal TIFF IFD with the source orientation. No claim of native sensor resolution.
        segment(0xe1,new byte[]{'E','x','i','f',0,0,'M','M',0,42,0,0,0,8,0,1,1,18,0,3,0,0,0,1,0,(byte)orientation,0,0,0,0,0,0});
        dqt(0,qY);dqt(1,qC);
        marker(0xc0);u16(17);b(8);u16(h);u16(w);b(3);
        b(1);b(0x22);b(0);b(2);b(0x11);b(1);b(3);b(0x11);b(1);
        dht(0,dc);dht(0x10,ac);
        marker(0xda);u16(12);b(3);b(1);b(0);b(2);b(0);b(3);b(0);b(0);b(63);b(0);
    }
    private void bits(int v,int n)throws IOException{
        if(n==0)return;
        bitBuffer=(bitBuffer<<n)|(v&((1<<n)-1));bitCount+=n;
        while(bitCount>=8){int x=(bitBuffer>>(bitCount-8))&255;b(x);if(x==255)b(0);bitCount-=8;}
    }
    private void huff(Huff h,int v)throws IOException{bits(h.code[v],h.length[v]);}
    private static int magnitude(int v){return v==0?0:32-Integer.numberOfLeadingZeros(Math.abs(v));}
    private void amplitude(int v,int n)throws IOException{if(n>0)bits(v>=0?v:v-1,n);}
    // Separable orthonormal DCT: paired samples exploit even/odd symmetry.
    private void dct(float[] a,int[] q){
        for(int y=0;y<8;y++){
            int p=y*8;
            float a0=a[p],a1=a[p+1],a2=a[p+2],a3=a[p+3],a4=a[p+4],a5=a[p+5],a6=a[p+6],a7=a[p+7];
            float s0=a0+a7,s1=a1+a6,s2=a2+a5,s3=a3+a4,d0=a0-a7,d1=a1-a6,d2=a2-a5,d3=a3-a4;
            for(int k=0;k<8;k++){float[] f=BASIS[k];tmp[p+k]=(k%2==0)?s0*f[0]+s1*f[1]+s2*f[2]+s3*f[3]:d0*f[0]+d1*f[1]+d2*f[2]+d3*f[3];}
        }
        for(int x=0;x<8;x++){
            float a0=tmp[x],a1=tmp[8+x],a2=tmp[16+x],a3=tmp[24+x],a4=tmp[32+x],a5=tmp[40+x],a6=tmp[48+x],a7=tmp[56+x];
            float s0=a0+a7,s1=a1+a6,s2=a2+a5,s3=a3+a4,d0=a0-a7,d1=a1-a6,d2=a2-a5,d3=a3-a4;
            for(int k=0;k<8;k++){float[] f=BASIS[k];int p=k*8+x;float v=(k%2==0)?s0*f[0]+s1*f[1]+s2*f[2]+s3*f[3]:d0*f[0]+d1*f[1]+d2*f[2]+d3*f[3];coeff[p]=Math.round(v/q[p]);}
        }
    }
    private void encodeBlock(float[] a,int component)throws IOException{
        dct(a,component==0?qY:qC);
        int diff=coeff[0]-last[component];last[component]=coeff[0];int n=magnitude(diff);huff(dc,n);amplitude(diff,n);
        int zeros=0;
        for(int i=1;i<64;i++){
            int v=Math.max(-1023,Math.min(1023,coeff[ZIG[i]]));
            if(v==0){zeros++;continue;}
            while(zeros>=16){huff(ac,240);zeros-=16;}
            n=magnitude(v);huff(ac,(zeros<<4)|n);amplitude(v,n);zeros=0;
        }
        if(zeros>0)huff(ac,0);
    }
    private void pixels(int[] rows,int w,int count,int left){
        Arrays.fill(blocks[4],0);Arrays.fill(blocks[5],0);
        for(int y=0;y<16;y++){
            int row=Math.min(y,count-1)*w;
            for(int x=0;x<16;x++){
                int p=rows[row+Math.min(left+x,w-1)],r=(p>>16)&255,g=(p>>8)&255,bl=p&255;
                int block=(y/8)*2+x/8, i=(y%8)*8+x%8, c=(y/2)*8+x/2;
                blocks[block][i]=((77*r+150*g+29*bl+128)>>8)-128;
                blocks[4][c]+=(-43*r-85*g+128*bl)/1024f;
                blocks[5][c]+=(128*r-107*g-21*bl)/1024f;
            }
        }
    }
    public static void write(OutputStream output,int w,int h,int quality,int orientation,Rows source)throws IOException{
        if(w<1||h<1||w>65535||h>65535||orientation<1||orientation>8)throw new IllegalArgumentException("Invalid JPEG dimensions/orientation");
        SrJpeg j=new SrJpeg(output,quality);j.headers(w,h,orientation);
        int[] rows=new int[Math.multiplyExact(w,16)];
        for(int y=0;y<h;y+=16){
            int n=Math.min(16,h-y);source.read(y,n,rows);
            for(int x=0;x<w;x+=16){j.pixels(rows,w,n,x);for(int i=0;i<4;i++)j.encodeBlock(j.blocks[i],0);j.encodeBlock(j.blocks[4],1);j.encodeBlock(j.blocks[5],2);}
        }
        if(j.bitCount>0)j.bits((1<<(8-j.bitCount))-1,8-j.bitCount);
        j.marker(0xd9);j.out.flush();
    }
}
